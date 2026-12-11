package io.github.amichne.kast.runtime.hosted.packs

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CALLBACK_EFFECT_MANIFEST_FILE
import io.github.amichne.kast.protocol.contract.CallbackEffectFileRead
import io.github.amichne.kast.protocol.contract.CallbackEffectGlobExpansion
import io.github.amichne.kast.protocol.contract.CallbackEffectPackFiles
import io.github.amichne.kast.protocol.contract.CallbackEffectPackGlob
import io.github.amichne.kast.protocol.contract.CallbackEffectPackPath
import io.github.amichne.kast.protocol.contract.MAX_CALLBACK_EFFECT_DOCUMENT_BYTES
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.streams.asSequence

/**
 * The only Host reads of callback effect pack files: the manifest at the workspace root, and the regular files under
 * each glob's literal base. Every read resolves links and must stay inside the real workspace root.
 */
internal class HostedCallbackEffectPackFiles(private val root: Path) : CallbackEffectPackFiles {
    private val realRoot: Path? =
        try {
            root.toRealPath()
        } catch (_: IOException) {
            null
        }

    override fun manifest(): CallbackEffectFileRead = readFile(root.resolve(CALLBACK_EFFECT_MANIFEST_FILE))

    override fun expand(glob: CallbackEffectPackGlob): CallbackEffectGlobExpansion {
        val workspace = realRoot ?: return CallbackEffectGlobExpansion.Unreadable
        val base = glob.base.fold(root) { path, segment -> path.resolve(segment) }
        if (!Files.isDirectory(base)) return CallbackEffectGlobExpansion.Matched(emptyList())
        val realBase =
            try {
                base.toRealPath()
            } catch (_: IOException) {
                return CallbackEffectGlobExpansion.Unreadable
            }
        if (!realBase.startsWith(workspace)) return CallbackEffectGlobExpansion.OutsideWorkspace
        val files =
            try {
                Files.walk(base, MAX_GLOB_DEPTH).use { paths ->
                    paths.asSequence().filterNot { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }.take(MAX_GLOB_FILES + 1).toList()
                }
            } catch (_: IOException) {
                return CallbackEffectGlobExpansion.Unreadable
            } catch (_: java.io.UncheckedIOException) {
                return CallbackEffectGlobExpansion.Unreadable
            }
        if (files.size > MAX_GLOB_FILES) return CallbackEffectGlobExpansion.Unreadable
        val matched = mutableListOf<CallbackEffectPackPath>()
        for (file in files) {
            val relative = root.relativize(file).joinToString("/")
            val path =
                when (val parsed = CallbackEffectPackPath.parse(relative)) {
                    is Refinement.Refined -> parsed.value
                    is Refinement.Rejected -> continue
                }
            if (!glob.matches(path)) continue
            val real =
                try {
                    file.toRealPath()
                } catch (_: IOException) {
                    return CallbackEffectGlobExpansion.Unreadable
                }
            if (!real.startsWith(workspace)) return CallbackEffectGlobExpansion.OutsideWorkspace
            if (Files.isRegularFile(real)) matched += path
        }
        return CallbackEffectGlobExpansion.Matched(matched.sorted())
    }

    override fun read(path: CallbackEffectPackPath): CallbackEffectFileRead =
        readFile(path.value.split('/').fold(root) { resolved, segment -> resolved.resolve(segment) })

    private fun readFile(file: Path): CallbackEffectFileRead {
        val workspace = realRoot ?: return CallbackEffectFileRead.Unreadable
        return try {
            val real = file.toRealPath()
            when {
                !real.startsWith(workspace) -> CallbackEffectFileRead.Unreadable
                !Files.isRegularFile(real) -> CallbackEffectFileRead.Unreadable
                Files.size(real) > MAX_CALLBACK_EFFECT_DOCUMENT_BYTES -> CallbackEffectFileRead.Oversized
                else -> CallbackEffectFileRead.Found(Files.readAllBytes(real))
            }
        } catch (_: NoSuchFileException) {
            CallbackEffectFileRead.Missing
        } catch (_: IOException) {
            CallbackEffectFileRead.Unreadable
        }
    }

    private companion object {
        const val MAX_GLOB_DEPTH = 16
        const val MAX_GLOB_FILES = 10_000
    }
}

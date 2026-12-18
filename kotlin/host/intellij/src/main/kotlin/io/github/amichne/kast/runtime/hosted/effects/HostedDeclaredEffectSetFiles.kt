package io.github.amichne.kast.runtime.hosted.effects

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CALLBACK_EFFECT_MANIFEST_FILE
import io.github.amichne.kast.protocol.contract.CallbackEffectFileRead
import io.github.amichne.kast.protocol.contract.CallbackEffectGlobExpansion
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFiles
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetGlob
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetPath
import io.github.amichne.kast.protocol.contract.LEGACY_CALLBACK_EFFECT_MANIFEST_FILE
import io.github.amichne.kast.protocol.contract.LegacyManifestPresence
import io.github.amichne.kast.protocol.contract.MAX_CALLBACK_EFFECT_DOCUMENT_BYTES
import io.github.amichne.kast.protocol.contract.MAX_DECLARED_EFFECT_SETS
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import kotlin.streams.asSequence

/**
 * The only Host reads of declared effect set files: the manifest at the workspace root, and the regular files under
 * each glob's literal base. Every read resolves links and must stay inside the real workspace root.
 */
internal class HostedDeclaredEffectSetFiles(private val root: Path) : DeclaredEffectSetFiles {
    private val realRoot: Path? =
        try {
            root.toRealPath()
        } catch (_: IOException) {
            null
        }

    override fun manifest(): CallbackEffectFileRead = readFile(root.resolve(CALLBACK_EFFECT_MANIFEST_FILE))

    /** Any entry at the legacy name counts, including a link: Kast only names it, and never reads it. */
    override fun legacyManifest(): LegacyManifestPresence =
        if (Files.exists(root.resolve(LEGACY_CALLBACK_EFFECT_MANIFEST_FILE), LinkOption.NOFOLLOW_LINKS))
            LegacyManifestPresence.Present
        else LegacyManifestPresence.Absent

    override fun expand(glob: DeclaredEffectSetGlob): CallbackEffectGlobExpansion {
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
        // Match inside the walk, before the cap: unrelated files never use up the allowance.
        val matched =
            try {
                Files.walk(base, MAX_GLOB_DEPTH).use { paths ->
                    paths
                        .asSequence()
                        .filterNot { Files.isDirectory(it, LinkOption.NOFOLLOW_LINKS) }
                        .mapNotNull { file -> setPath(file)?.takeIf(glob::matches)?.let { file to it } }
                        .take(MAX_DECLARED_EFFECT_SETS + 1)
                        .toList()
                }
            } catch (_: IOException) {
                return CallbackEffectGlobExpansion.Unreadable
            } catch (_: java.io.UncheckedIOException) {
                return CallbackEffectGlobExpansion.Unreadable
            }
        for ((file, _) in matched) {
            val real =
                try {
                    file.toRealPath()
                } catch (_: IOException) {
                    return CallbackEffectGlobExpansion.Unreadable
                }
            if (!real.startsWith(workspace)) return CallbackEffectGlobExpansion.OutsideWorkspace
        }
        // More than the set limit is returned as is; ingress rejects it as too many sets.
        return CallbackEffectGlobExpansion.Matched(matched.map { it.second }.sorted())
    }

    /** A file whose workspace-relative path is not a set path cannot match any pattern, so it is not a candidate. */
    private fun setPath(file: Path): DeclaredEffectSetPath? =
        when (val parsed = DeclaredEffectSetPath.parse(root.relativize(file).joinToString("/"))) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> null
        }

    override fun read(path: DeclaredEffectSetPath): CallbackEffectFileRead =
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
    }
}

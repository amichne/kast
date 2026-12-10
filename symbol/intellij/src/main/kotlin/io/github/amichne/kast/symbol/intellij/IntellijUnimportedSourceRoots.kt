package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ModelOwnedSourceRoot
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.call
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/** Whether a selected directory holds Kotlin or Java source on disk that a read would have to reach. */
internal enum class IntellijUnimportedSourcePresence {
    PRESENT,
    ABSENT,
}

/**
 * The one effect the unimported-root check needs. The imported Gradle model owns conventional source directories
 * whether or not they exist, while the IDE model holds only the ones present at import. A directory created later is
 * owned but not indexed; this observer reports whether such a directory now holds source.
 */
internal fun interface IntellijUnimportedSourceObserver {
    fun observe(selection: Path, containment: SymbolDiscoveryContainment): IntellijUnimportedSourcePresence
}

/** Whether a scope compilation must prove that no owned but unimported source root holds source. */
internal sealed interface IntellijUnimportedRootCheck {
    /** An exact lookup reads one retained declaration; roots it never names cannot change its answer. */
    data object NotRequired : IntellijUnimportedRootCheck

    data class Observed(val observer: IntellijUnimportedSourceObserver) : IntellijUnimportedRootCheck

    /**
     * Whether a selected root that the IDE model does not admit holds source on disk inside the directory restriction.
     * Only roots that already passed ownership, policy, and source-set selection reach this check.
     */
    fun holdsSource(
        workspace: CanonicalWorkspaceRoot,
        directory: SymbolDiscoveryDirectoryConstraint?,
        unadmitted: List<ModelOwnedSourceRoot>,
        observation: IntellijReadObservation,
    ): Boolean {
        val observer =
            when (this) {
                NotRequired -> return false
                is Observed -> observer
            }
        val requested = directory?.let { Path.of(workspace.value).resolve(it.directory.value).normalize() }
        return unadmitted.any { root ->
            val path = Path.of(root.sourceRoot.value)
            val selection =
                when {
                    directory == null || requested == null -> path to SymbolDiscoveryContainment.DESCENDANTS
                    requested.startsWith(path) -> requested to directory.containment
                    directory.containment == SymbolDiscoveryContainment.DESCENDANTS && path.startsWith(requested) ->
                        path to SymbolDiscoveryContainment.DESCENDANTS
                    else -> null
                }
            selection != null &&
                observation.call(IntellijReadCall.DISCOVERY_SCOPE_ROOT_ADMISSION) {
                    observer.observe(selection.first, selection.second)
                } == IntellijUnimportedSourcePresence.PRESENT
        }
    }
}

/**
 * Reads the disk below one selection, stopping at the first source file. Hidden directories, `build` outputs, and IDE
 * exclusions are skipped: files there are outside every read by design.
 */
internal class DiskUnimportedSourceObserver(private val excluded: (Path) -> Boolean) :
    IntellijUnimportedSourceObserver {
    override fun observe(selection: Path, containment: SymbolDiscoveryContainment): IntellijUnimportedSourcePresence {
        if (excluded(selection)) return IntellijUnimportedSourcePresence.ABSENT
        if (Files.isRegularFile(selection)) return presence(isSource(selection))
        if (!Files.isDirectory(selection)) return IntellijUnimportedSourcePresence.ABSENT
        var found = false
        val depth =
            when (containment) {
                SymbolDiscoveryContainment.DIRECT -> 1
                SymbolDiscoveryContainment.DESCENDANTS -> Int.MAX_VALUE
            }
        Files.walkFileTree(
            selection,
            emptySet(),
            depth,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                    if (dir != selection && (skippedDirectory(dir) || excluded(dir))) FileVisitResult.SKIP_SUBTREE
                    else FileVisitResult.CONTINUE

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (attrs.isRegularFile && isSource(file) && !excluded(file)) {
                        found = true
                        return FileVisitResult.TERMINATE
                    }
                    return FileVisitResult.CONTINUE
                }

                // An unreadable entry is no evidence of source; readable siblings still decide.
                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE
            },
        )
        return presence(found)
    }

    private fun presence(found: Boolean): IntellijUnimportedSourcePresence =
        if (found) IntellijUnimportedSourcePresence.PRESENT else IntellijUnimportedSourcePresence.ABSENT

    private fun skippedDirectory(dir: Path): Boolean {
        val name = dir.fileName?.toString() ?: return false
        return name.startsWith(".") || name == "build"
    }

    private fun isSource(file: Path): Boolean {
        val name = file.fileName?.toString() ?: return false
        return name.endsWith(".kt") || name.endsWith(".java") || name.endsWith(".kts") && !name.endsWith(".gradle.kts")
    }
}

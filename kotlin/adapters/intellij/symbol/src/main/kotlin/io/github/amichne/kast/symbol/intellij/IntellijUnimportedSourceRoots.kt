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

    /**
     * The probe spent its budget before it found source or finished the tree. Absence was not proven, so the check
     * fails closed exactly as for [PRESENT]: the query is rejected with the same reimport recovery rather than
     * reporting an emptiness nobody examined.
     */
    UNDETERMINED,
}

/**
 * Deepest-owner qualification for the probe, the same rule [IntellijModelPathPolicy.SourceRoots] applies to reads. A
 * file is evidence only when its deepest owning root is the [selected] unimported root; a file that a deeper root owns
 * is outside this check, even when it lies below [selected]. Every probe of one scope shares one [owners] set, so a
 * workspace with many absent roots pays one lookup for each, not one copy of its owners.
 */
internal class IntellijUnimportedSourceOwnership(private val selected: Path, private val owners: Set<Path>) {
    /** Whether [file]'s deepest owning root is the selected unimported root. */
    fun owns(file: Path): Boolean =
        generateSequence(file) { it.parent }.firstOrNull { it == selected || it in owners } == selected

    /**
     * Whether nothing below [directory] can be evidence: its deepest owner is not selected, and the selected root does
     * not lie beneath it to take ownership back.
     */
    fun prunes(directory: Path): Boolean =
        !owns(directory) && !(selected != directory && selected.startsWith(directory))

    companion object {
        /** Every file below [root] is evidence: the root is the only owner. */
        fun only(root: Path): IntellijUnimportedSourceOwnership = IntellijUnimportedSourceOwnership(root, setOf(root))
    }
}

/**
 * The one effect the unimported-root check needs. The imported Gradle model owns conventional source directories
 * whether or not they exist, while the IDE model holds only the ones present at import. A directory created later is
 * owned but not indexed; this observer reports whether such a directory now holds source that [ownership] assigns to a
 * selected unimported root.
 */
internal fun interface IntellijUnimportedSourceObserver {
    fun observe(
        selection: Path,
        containment: SymbolDiscoveryContainment,
        ownership: IntellijUnimportedSourceOwnership,
    ): IntellijUnimportedSourcePresence
}

/**
 * Each of [unadmitted] that holds source on disk inside the directory restriction, or could not be proven free of it,
 * in their order. Only roots that already passed ownership, policy and source-set selection reach this check; [owners]
 * are every owned root, so deeper owners keep their files. Every root is probed for the files whose deepest owner it
 * is, so a rejection names each one.
 */
internal fun IntellijUnimportedSourceObserver.holdingSource(
    workspace: CanonicalWorkspaceRoot,
    directory: SymbolDiscoveryDirectoryConstraint?,
    unadmitted: List<ModelOwnedSourceRoot>,
    owners: List<ModelOwnedSourceRoot>,
    observation: IntellijReadObservation,
): List<ModelOwnedSourceRoot> {
    if (unadmitted.isEmpty()) return emptyList()
    val ownerPaths = (owners + unadmitted).map { Path.of(it.sourceRoot.value) }.toSet()
    val requested = directory?.let { Path.of(workspace.value).resolve(it.directory.value).normalize() }
    return unadmitted.filter { root ->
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
                // Each root answers for its own files only, so a deeper unimported root is named, not its ancestor.
                observe(selection.first, selection.second, IntellijUnimportedSourceOwnership(path, ownerPaths))
            } != IntellijUnimportedSourcePresence.ABSENT
    }
}

/**
 * The Host's view of the check for its saved-import reuse decision: the owned roots outside the IDE model that hold
 * source on disk, by the same evidence rule and budget a query's coverage applies. A reused model that leaves such a
 * root out would reject every query whose scope meets it, so the Host imports again instead.
 */
object IntellijUnimportedSourceRoots {
    /**
     * Each of [unadmitted] that holds source its own ownership assigns to it, or whose probe spent its budget first.
     * [excluded] names paths outside every read; [cancellation] throws to stop the walk.
     */
    fun holdingSource(
        workspace: CanonicalWorkspaceRoot,
        unadmitted: List<ModelOwnedSourceRoot>,
        owners: List<ModelOwnedSourceRoot>,
        excluded: (Path) -> Boolean,
        cancellation: () -> Unit,
    ): List<ModelOwnedSourceRoot> =
        DiskUnimportedSourceObserver(excluded, cancellation = cancellation)
            .holdingSource(workspace, null, unadmitted, owners, IntellijReadObservation.None)
}

/**
 * Reads the disk below one selection, stopping at the first source file its ownership assigns to a selected root.
 * Hidden directories, `build` outputs, IDE exclusions, and subtrees that only unselected owners hold are skipped: files
 * there are outside every read of this scope. The walk checks [cancellation] at every entry and visits at most [budget]
 * entries; a walk that exhausts the budget is [IntellijUnimportedSourcePresence.UNDETERMINED].
 */
internal class DiskUnimportedSourceObserver(
    private val excluded: (Path) -> Boolean,
    private val budget: Int = MAX_VISITED_ENTRIES,
    private val cancellation: () -> Unit,
) : IntellijUnimportedSourceObserver {
    override fun observe(
        selection: Path,
        containment: SymbolDiscoveryContainment,
        ownership: IntellijUnimportedSourceOwnership,
    ): IntellijUnimportedSourcePresence {
        cancellation()
        if (excluded(selection)) return IntellijUnimportedSourcePresence.ABSENT
        if (Files.isRegularFile(selection)) return presence(isSource(selection) && ownership.owns(selection))
        if (!Files.isDirectory(selection)) return IntellijUnimportedSourcePresence.ABSENT
        var result = IntellijUnimportedSourcePresence.ABSENT
        var visited = 0
        val depth =
            when (containment) {
                SymbolDiscoveryContainment.DIRECT -> 1
                SymbolDiscoveryContainment.DESCENDANTS -> Int.MAX_VALUE
            }

        /** Counts one entry and checks cancellation; false once the budget is spent. */
        fun admitted(): Boolean {
            cancellation()
            if (++visited <= budget) return true
            result = IntellijUnimportedSourcePresence.UNDETERMINED
            return false
        }

        Files.walkFileTree(
            selection,
            emptySet(),
            depth,
            object : SimpleFileVisitor<Path>() {
                override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult =
                    when {
                        !admitted() -> FileVisitResult.TERMINATE
                        ownership.prunes(dir) -> FileVisitResult.SKIP_SUBTREE
                        dir != selection && (skippedDirectory(dir) || excluded(dir)) -> FileVisitResult.SKIP_SUBTREE
                        else -> FileVisitResult.CONTINUE
                    }

                override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
                    if (!admitted()) return FileVisitResult.TERMINATE
                    if (attrs.isRegularFile && isEvidence(file, ownership)) {
                        result = IntellijUnimportedSourcePresence.PRESENT
                        return FileVisitResult.TERMINATE
                    }
                    return FileVisitResult.CONTINUE
                }

                // An unreadable entry is no evidence of source; readable siblings still decide.
                override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult =
                    if (admitted()) FileVisitResult.CONTINUE else FileVisitResult.TERMINATE
            },
        )
        return result
    }

    private fun isEvidence(file: Path, ownership: IntellijUnimportedSourceOwnership): Boolean =
        isSource(file) && ownership.owns(file) && !excluded(file)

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

    companion object {
        /**
         * Entries (directories, files, and unreadable entries) one probe may visit. A source root that holds source
         * reaches a file long before this; a larger tree without one is not proven empty and fails closed.
         */
        const val MAX_VISITED_ENTRIES: Int = 10_000
    }
}

package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.fileTypes.FileTypeManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.project.RootsChangeRescanningInfo
import com.intellij.openapi.roots.ex.ProjectRootManagerEx
import com.intellij.openapi.util.EmptyRunnable
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.openapi.vfs.newvfs.ManagingFS
import com.intellij.openapi.vfs.newvfs.persistent.FSRecords

/** What loading the covered directories did to the file records of a restored storage. */
internal enum class CoveredChildrenLoad {
    /** Every covered directory already had its children on record, so the refresh reports each change as an event. */
    RECORDED,

    /** Some directory or archive had no record of its children. Reading them adds files without any event. */
    ADDED_WITHOUT_EVENTS,
}

/**
 * Loads the covered directories before a refresh, and repairs the index where that adds files silently. The IDE skips
 * its scan of a restored project, and indexes a file later only for an event. A registered source root that was created
 * while no Host ran gets neither: its files would be readable, searched by no query, and missing from complete answers.
 * The same holds for a library archive that was created while no Host ran. One total rescan indexes them. It runs at
 * most once in a Host lifetime, because every later file arrives as an event. [restored] is false for new storage,
 * which the IDE scans anyway. Confined to the EDT.
 */
internal class RestoredIndexCoverage(
    private val project: Project,
    private val restored: () -> Boolean = { !FSRecords.getInstance().initializationResult().vfsCreatedAnew },
) {
    private enum class FirstLoad {
        PENDING,
        SETTLED,
    }

    private var firstLoad = FirstLoad.PENDING

    fun load(sessions: List<RefreshSessionRoots>, libraries: LibraryFiles) {
        val loads = sessions.map(::loadCoveredChildren)
        when (firstLoad) {
            FirstLoad.SETTLED -> return
            FirstLoad.PENDING -> firstLoad = FirstLoad.SETTLED
        }
        if (CoveredChildrenLoad.ADDED_WITHOUT_EVENTS !in loads + recordedEntries(libraries) || !restored()) return
        Logger.getInstance(RestoredIndexCoverage::class.java).info("kast_restored_index rescan=TOTAL")
        WriteAction.run<RuntimeException> {
            ProjectRootManagerEx.getInstanceEx(project)
                .makeRootsChange(EmptyRunnable.getInstance(), RootsChangeRescanningInfo.TOTAL_RESCAN)
        }
    }
}

/** The index reads each archive of class files, so an archive without a record of its entries is not in the index. */
private fun recordedEntries(libraries: LibraryFiles): CoveredChildrenLoad =
    if (libraries.classArchiveRoots.all(ManagingFS.getInstance()::areChildrenLoaded)) CoveredChildrenLoad.RECORDED
    else CoveredChildrenLoad.ADDED_WITHOUT_EVENTS

/**
 * Native refresh lists a directory from disk only when all its children are loaded; otherwise it checks only the
 * children it already knows. A Host that starts on persisted storage has loaded none, so without this a file created
 * since its previous lifetime stays invisible and its absence looks complete. Loading reads the persisted children of
 * the covered directories, which the refresh then compares with the disk. Archive roots are skipped: their refresh
 * compares the archive file itself, and their entries can number in the hundreds of thousands. A directory the IDE
 * ignores, such as `.git` or `node_modules`, is outside every project, so the walk does not load it: such a tree can
 * hold hundreds of thousands of files. Runs on the EDT before the session's refresh starts.
 */
@IgnorableReturnValue
internal fun loadCoveredChildren(session: RefreshSessionRoots): CoveredChildrenLoad {
    val records = ManagingFS.getInstance()
    val directories = session.roots.filter { it.isInLocalFileSystem && it.isDirectory }
    var load = CoveredChildrenLoad.RECORDED
    fun observe(directory: VirtualFile) {
        if (!records.areChildrenLoaded(directory)) load = CoveredChildrenLoad.ADDED_WITHOUT_EVENTS
    }
    if (!session.recursive) {
        directories.onEach(::observe).forEach { it.children }
        return load
    }
    val ignored = FileTypeManager.getInstance()
    val descend =
        object : VirtualFileVisitor<Unit>(VirtualFileVisitor.NO_FOLLOW_SYMLINKS) {
            override fun visitFile(file: VirtualFile): Boolean {
                if (!file.isDirectory || ignored.isFileIgnored(file)) return false
                observe(file)
                return true
            }
        }
    directories.forEach { VfsUtilCore.visitChildrenRecursively(it, descend) }
    return load
}

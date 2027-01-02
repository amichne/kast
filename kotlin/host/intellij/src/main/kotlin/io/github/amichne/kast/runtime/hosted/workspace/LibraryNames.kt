package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.openapi.vfs.newvfs.ManagingFS

/**
 * Loads the directories of library archives from the file storage of the IDE, and opens no archive.
 *
 * To resolve an import, the IDE looks for a package in each library. In a directory that this process has not loaded, a
 * name that the archive does not hold makes the IDE open the archive, although the storage has all its names. A build
 * has more than a thousand libraries, and the IDE opens them one after the other. From a cold disk, one import held the
 * first search for 23 to 31 seconds.
 *
 * The IDE loads the same directories itself in a check that it starts some seconds after the project opens and repeats
 * every few minutes. So this needs no memory that a Host does not use already. It only comes before the first read.
 */
internal class LibraryNames {
    @Volatile private var loaded: Set<VirtualFile> = emptySet()

    /** Runs off the EDT and outside a read action. A later call loads only the archives that are new in [roots]. */
    fun load(roots: List<VirtualFile>) {
        val wanted = roots.filterTo(hashSetOf(), VirtualFile::isValid)
        (wanted - loaded).forEach(::loadRecorded)
        loaded = wanted
    }

    /** To load a directory without a record, the IDE must open the archive, so such a directory stays as it is. */
    private fun loadRecorded(root: VirtualFile) {
        val records = ManagingFS.getInstance()
        VfsUtilCore.visitChildrenRecursively(
            root,
            object : VirtualFileVisitor<Unit>(NO_FOLLOW_SYMLINKS) {
                override fun visitFile(file: VirtualFile): Boolean =
                    file.isDirectory && records.areChildrenLoaded(file)
            },
        )
    }
}

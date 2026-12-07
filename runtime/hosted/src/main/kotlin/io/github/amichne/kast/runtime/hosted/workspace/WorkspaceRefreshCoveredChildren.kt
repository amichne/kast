package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileVisitor

/**
 * Native refresh lists a directory from disk only when all its children are loaded; otherwise it checks only the
 * children it already knows. A Host that starts on persisted storage has loaded none, so without this a file created
 * since its previous lifetime stays invisible and its absence looks complete. Loading reads the persisted children of
 * the covered directories, which the refresh then compares with the disk. Archive roots are skipped: their refresh
 * compares the archive file itself, and their entries can number in the hundreds of thousands. Runs on the EDT before
 * the session's refresh starts.
 */
internal fun loadCoveredChildren(session: RefreshSessionRoots) {
    val directories = session.roots.filter { it.isInLocalFileSystem && it.isDirectory }
    if (!session.recursive) {
        directories.forEach { it.children }
        return
    }
    val descend =
        object : VirtualFileVisitor<Unit>(VirtualFileVisitor.NO_FOLLOW_SYMLINKS) {
            override fun visitFile(file: VirtualFile): Boolean = file.isDirectory
        }
    directories.forEach { VfsUtilCore.visitChildrenRecursively(it, descend) }
}

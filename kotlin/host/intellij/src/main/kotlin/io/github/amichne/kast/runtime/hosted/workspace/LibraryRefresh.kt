package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.vfs.JarFileSystem
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.VirtualFileVisitor
import com.intellij.openapi.vfs.newvfs.ArchiveFileSystem
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import com.intellij.openapi.vfs.newvfs.VfsImplUtil
import io.github.amichne.kast.runtime.hosted.isWithin
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot

/**
 * The library files that a read must compare with the disk. A build can replace each of them in place, and an answer
 * about a library is complete only for the content that the IDE knows.
 *
 * A directory of attached sources outside the workspace is not here. It gives no fact to an answer, and it can hold
 * tens of thousands of files.
 */
internal class LibraryFiles(
    /** Library archives that can change and that the refresh of the workspace does not cover. */
    val outsideArchives: List<VirtualFile>,
    /** Directories of class files that the refresh of the workspace does not cover. */
    val outsideDirectories: List<VirtualFile>,
    /** The root of the entries of each archive of class files, inside and outside the workspace. */
    val classArchiveRoots: List<VirtualFile>,
    /** The root of the entries of each archive of attached sources, inside and outside the workspace. */
    val sourceArchiveRoots: List<VirtualFile>,
    /**
     * Paths of the declared libraries in which the IDE finds no content. A build can still create them. The IDE can
     * know the file itself, such as a symbolic link whose target is missing.
     */
    val absent: List<String>,
) {
    val archiveRoots: List<VirtualFile>
        get() = classArchiveRoots + sourceArchiveRoots

    val outside: List<VirtualFile>
        get() = outsideArchives + outsideDirectories

    companion object {
        val NONE =
            LibraryFiles(
                outsideArchives = emptyList(),
                outsideDirectories = emptyList(),
                classArchiveRoots = emptyList(),
                sourceArchiveRoots = emptyList(),
                absent = emptyList(),
            )

        /** The libraries that the project model declares. Needs a read action. */
        fun of(project: Project, root: CanonicalWorkspaceRoot): LibraryFiles {
            val libraries = OrderEnumerator.orderEntries(project).withoutSdk().librariesOnly()
            val classes = libraries.classes()
            val classRoots = classes.roots.toList()
            val classArchiveRoots = classRoots.filter { it.fileSystem is ArchiveFileSystem }
            val sourceArchiveRoots = libraries.sources().roots.filter { it.fileSystem is ArchiveFileSystem }
            return LibraryFiles(
                outsideArchives =
                    (classArchiveRoots + sourceArchiveRoots).mapNotNull(::archiveOf).filterNot {
                        it.isWatchedIn(root) || it.isNamedByContent()
                    },
                outsideDirectories = classRoots.filter { it.isInLocalFileSystem && !it.isWatchedIn(root) },
                classArchiveRoots = classArchiveRoots,
                sourceArchiveRoots = sourceArchiveRoots,
                absent =
                    classes.urls
                        .filter { VirtualFileManager.getInstance().findFileByUrl(it) == null }
                        .map { VfsUtilCore.urlToPath(it).substringBefore(JarFileSystem.JAR_SEPARATOR) }
                        .distinct(),
            )
        }
    }
}

/**
 * True for a file that the refresh of the workspace covers. The watcher of the IDE reports a change at the real path of
 * the file only, so a path through a symbolic link is not covered, also if its target is in the workspace.
 */
private fun VirtualFile.isWatchedIn(root: CanonicalWorkspaceRoot): Boolean =
    path.isWithin(root) && canonicalPath == path

/**
 * True for a file in the module cache of Gradle, `files-2.1/<group>/<name>/<version>/<SHA-1 of the file>/<file>`.
 * Gradle puts other content at another path. Such files are most of the libraries of a large build.
 */
private fun VirtualFile.isNamedByContent(): Boolean =
    path.split('/').let { names ->
        names.size > CACHED_FILE_DEPTH && names[names.size - CACHED_FILE_DEPTH] == "files-2.1"
    }

private const val CACHED_FILE_DEPTH = 6

/** The file of the archive whose entries [root] holds. The IDE can keep the entries of an archive that is gone. */
private fun archiveOf(root: VirtualFile): VirtualFile? =
    LocalFileSystem.getInstance().findFileByPath(root.path.substringBefore(JarFileSystem.JAR_SEPARATOR))

/**
 * Makes the IDE know the content that each library has on disk. Runs after the refresh of the workspace, off the EDT
 * and outside a read action, and returns when the IDE knows the content. An unchanged library costs one look at its
 * file and no write action.
 *
 * The platform does not do this alone. It lists a changed archive again only if this process opened the archive before
 * the change, and does so after the refresh returned. An archive that changed while no Host ran keeps its old entries.
 */
internal class LibraryRefresh {
    /** The libraries whose entries this refresh knows to be current, and the change count that it saw before. */
    private class Listed(val libraries: LibraryFiles, val changes: Long)

    private val names = LibraryNames()

    @Volatile private var listed = Listed(LibraryFiles.NONE, ChangedArchives.changes())

    fun refresh(libraries: LibraryFiles) {
        val files = LocalFileSystem.getInstance()
        val appeared = libraries.absent.mapNotNull(files::refreshAndFindFileByPath)
        compareWithDisk(libraries.outside + appeared)
        val changes = ChangedArchives.changes()
        if (listed.libraries === libraries && listed.changes == changes) return
        for (root in libraries.archiveRoots + appeared.mapNotNull(JarFileSystem.getInstance()::getRootByLocal)) {
            if (!root.isValid) continue
            when (val archive = archiveOf(root)) {
                null -> compareWithDisk(listOf(root))
                else -> ChangedArchives.listAgain(archive) { listAgain(root) }
            }
        }
        names.load(libraries.archiveRoots)
        listed = Listed(libraries, changes)
    }

    /**
     * Compares the known entries below [root] with its archive. The refresh lists a directory only if the IDE has
     * loaded its children, so this loads them first. It finds a changed entry by its time and length only. An archive
     * with fixed entry times can hide a change, so each entry that the refresh calls unchanged counts as changed too.
     */
    private fun listAgain(root: VirtualFile) {
        val before = knownEntries(root).associateWith(VirtualFile::getModificationStamp)
        compareWithDisk(listOf(root))
        val unchanged = before.filter { (entry, stamp) -> entry.isValid && entry.modificationStamp == stamp }
        VfsImplUtil.forceRefresh(false, unchanged.keys)
    }

    private fun knownEntries(root: VirtualFile): List<VirtualFile> = buildList {
        VfsUtilCore.visitChildrenRecursively(
            root,
            object : VirtualFileVisitor<Unit>() {
                override fun visitFile(file: VirtualFile): Boolean {
                    if (!file.isDirectory) add(file)
                    return true
                }
            },
        )
    }

    private fun compareWithDisk(files: List<VirtualFile>) {
        if (files.isEmpty()) return
        files.forEach { VfsUtil.markDirty(true, false, it) }
        RefreshQueue.getInstance().refresh(async = false, recursive = true, finishRunnable = null, files = files)
    }
}

package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.VfsImplUtil
import com.intellij.openapi.vfs.newvfs.persistent.PersistentFS
import io.github.amichne.kast.runtime.hosted.workspace.LibraryNames
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarOutputStream

/**
 * A Host that starts again has the names of each library on record, and none of them in memory. A name that only the
 * archive on disk holds shows if the IDE opened the archive.
 */
class NativeLibraryNamesTest : NativeSmartModeFixtureTest() {
    fun testAMissingNameOpensNoArchiveAfterTheLoad() {
        val library = recordedLibrary()
        LibraryNames().load(listOf(library.root))
        library.write("First", "Second")
        assertNull(library.directory.findChild("Second.class"))
        assertNotNull(library.directory.findChild("First.class"))
    }

    /** Without the load, the same lookup opens the archive. */
    fun testAMissingNameOpensTheArchiveWithoutTheLoad() {
        val library = recordedLibrary()
        library.write("First", "Second")
        assertNotNull(library.directory.findChild("Second.class"))
    }

    /** To list an archive that is not on record, the IDE must open it. That stays with the index. */
    fun testTheLoadDoesNotListAnArchiveThatIsNotOnRecord() {
        val library = library()
        LibraryNames().load(listOf(library.root))
        assertFalse(PersistentFS.getInstance().areChildrenLoaded(library.root))
    }

    private fun recordedLibrary(): Library {
        val library = library()
        // Writes the record as the index does, and loads nothing into memory.
        for (directory in listOf(library.root, library.directory)) PersistentFS.getInstance().listAll(directory)
        return library
    }

    private fun library(): Library {
        val archive = Files.createTempDirectory("recorded-library").toRealPath().resolve("library.jar")
        write(archive, listOf("First"))
        val root = checkNotNull(VirtualFileManager.getInstance().refreshAndFindFileByUrl("jar://$archive!/"))
        return Library(archive, root)
    }

    private class Library(private val archive: Path, val root: VirtualFile) {
        val directory: VirtualFile by lazy { checkNotNull(root.findChild("acme")) }

        /** A new file with the same path. The IDE gets no event, as in a build that runs while no Host runs. */
        fun write(vararg classes: String) {
            write(archive, classes.toList())
            VfsImplUtil.releaseHandler(archive.toString())
        }
    }

    private companion object {
        fun write(archive: Path, classes: List<String>) =
            JarOutputStream(Files.newOutputStream(archive)).use { jar ->
                for (name in classes) {
                    jar.putNextEntry(JarEntry("acme/$name.class"))
                    jar.closeEntry()
                }
            }
    }
}

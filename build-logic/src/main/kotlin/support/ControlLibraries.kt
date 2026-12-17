package support

import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import org.gradle.api.file.FileCollection
import org.gradle.api.tasks.Sync

enum class ControlLibraryLayout { LIBRARIES, PRODUCT }

/** Both Sync tasks own their destination. Never change a dependency cache file or its permissions. */
fun Sync.copyControlLibraries(libraries: FileCollection, layout: ControlLibraryLayout) {
    from(libraries) {
        if (layout == ControlLibraryLayout.PRODUCT) into("lib")
        filePermissions { unix("644") }
    }
    // Sync opens existing destinations before setting permissions. Drop only stale read-only copies
    // left by older builds, in the same output directory Sync already replaces.
    doFirst {
        val root = (this as Sync).destinationDir.toPath()
        val directory = when (layout) {
            ControlLibraryLayout.LIBRARIES -> root
            ControlLibraryLayout.PRODUCT -> root.resolve("lib")
        }
        removeReadOnlyCopies(directory)
    }
}

private fun removeReadOnlyCopies(directory: Path) {
    if (!Files.isDirectory(directory, NOFOLLOW_LINKS)) return
    Files.newDirectoryStream(directory, "*.jar").use { files ->
        for (file in files) {
            if (Files.isRegularFile(file, NOFOLLOW_LINKS) && !Files.isWritable(file)) Files.delete(file)
        }
    }
}

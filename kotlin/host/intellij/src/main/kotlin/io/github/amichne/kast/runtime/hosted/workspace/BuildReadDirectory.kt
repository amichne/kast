package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.util.io.NioFiles
import java.nio.file.Files
import java.nio.file.Path

/**
 * One new directory for one import, in the private [storage] of the Host. It holds the init script, which writes its
 * results beside itself.
 */
internal class BuildReadDirectory(storage: Path) {
    private val directory = Files.createTempDirectory(Files.createDirectories(storage), "import").toRealPath()
    val script: Path = directory.resolve(SCRIPT)

    init {
        val text = checkNotNull(BuildReadDirectory::class.java.getResourceAsStream("/kast-gradle/$SCRIPT"))
        text.use { Files.copy(it, script) }
    }

    /** The text of each result. One import can run several builds. */
    fun results(): List<String> =
        CheckoutWalk(directory) { false }.entriesOf(directory).filter { "$it".endsWith(".json") }.map(Files::readString)

    fun delete() = NioFiles.deleteRecursively(directory)

    companion object {
        const val SCRIPT = "build-reads.init.gradle"
    }
}

package io.github.amichne.kast.platform.filesystem

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf
import org.junit.jupiter.api.io.TempDir

class HostLaunchFilesTest {
    @Test
    fun `an absent private override differs from a link or oversized file`(@TempDir state: Path) {
        val root = state.toRealPath()
        val options = root.resolve("settings")
        assertEquals(Refinement.Refined(emptyList<String>()), HostLaunchFiles.privateOptions(options))
        val external = Files.writeString(root.resolve("borrowed"), "-Xmx1g")
        Files.createSymbolicLink(options, external)
        assertEquals(Refinement.Rejected(LaunchReadFailure.INVALID), HostLaunchFiles.privateOptions(options))
        Files.delete(options)
        Files.writeString(options, "x".repeat(65536))
        assertInstanceOf<Refinement.Refined<*>>(HostLaunchFiles.options(options))
        Files.writeString(options, "x".repeat(65537))
        assertEquals(Refinement.Rejected(LaunchReadFailure.INVALID), HostLaunchFiles.options(options))
    }

    @Test
    fun `a borrowed font file or log blocks launch and stays untouched`(@TempDir state: Path) {
        val files = HostLaunchFiles(state)
        val borrowed = Files.writeString(state.resolve("borrowed"), "original")
        for (path in listOf(files.fontConfiguration, files.launcherLog)) {
            Files.createSymbolicLink(path, borrowed)
            assertEquals(LaunchWrite.FAILED, files.write("settings", FontConfiguration.Bundled("fonts"), "diagnostic"))
            assertEquals("original", Files.readString(borrowed))
            Files.delete(path)
        }
    }

    @Test
    fun `a launch discards only the global model cache of the last run`(@TempDir state: Path) {
        val borrowed = Files.writeString(state.resolve("borrowed"), "original")
        val cache = Files.createDirectories(state.resolve("system/global-model-cache"))
        Files.writeString(cache.resolve("cache.data"), "an SDK that the settings do not hold")
        Files.createSymbolicLink(cache.resolve("link"), borrowed)
        val index = Files.writeString(Files.createDirectory(state.resolve("system/index")).resolve("stub"), "index")
        assertEquals(
            LaunchWrite.READY,
            HostLaunchFiles(state).write("settings", FontConfiguration.Absent, "diagnostic"),
        )
        assertEquals(false, Files.exists(cache))
        assertEquals("index", Files.readString(index))
        assertEquals("original", Files.readString(borrowed))
    }

    @Test
    fun `selected product metadata may be linked but remains bounded`(@TempDir root: Path) {
        val metadata = Files.writeString(root.resolve("selected"), "vendor metadata")
        val product = Files.createSymbolicLink(root.resolve("product-info.json"), metadata)
        assertEquals(Refinement.Refined("vendor metadata"), HostLaunchFiles.product(product))
        // Launch interprets the document. The file reader bounds bytes, including multibyte UTF-8.
        val atLimit = "é".repeat(524_288)
        Files.writeString(metadata, atLimit)
        assertEquals(1_048_576L, Files.size(product))
        assertEquals(Refinement.Refined(atLimit), HostLaunchFiles.product(product))
        Files.writeString(metadata, atLimit + "x")
        assertEquals(Refinement.Rejected(LaunchReadFailure.INVALID), HostLaunchFiles.product(product))
    }

    @Test
    fun `a missing vendor file fails read admission`(@TempDir root: Path) {
        assertEquals(
            Refinement.Rejected(LaunchReadFailure.UNAVAILABLE),
            HostLaunchFiles.options(root.resolve("missing")),
        )
    }
}

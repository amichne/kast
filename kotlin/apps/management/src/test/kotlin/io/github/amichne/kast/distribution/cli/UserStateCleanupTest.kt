package io.github.amichne.kast.distribution.cli

import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.junit.jupiter.api.io.TempDir

class UserStateCleanupTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `cleanup removes inactive owned endpoint state and reports its completion`() {
        val home = home()
        Files.createFile(endpoint(home).resolve("owner.lock"))
        val observed = mutableListOf<UninstallCleanupObservation>()
        cleanupUninstalledUserState(home, observed::add)
        assertFalse(Files.exists(home.resolve(".kast")))
        assertEquals(
            listOf(
                UninstallCleanupObservation.Started(UninstallArtifact.USER_STATE),
                UninstallCleanupObservation.Completed(UninstallArtifact.USER_STATE),
            ),
            observed,
        )
    }

    @Test
    fun `active endpoint retains all user state`() {
        val home = home()
        val lock = endpoint(home).resolve("owner.lock")
        FileChannel.open(lock, StandardOpenOption.CREATE, StandardOpenOption.WRITE).use { channel ->
            channel.lock().use {
                val rejection = assertThrows<ManagementRejected> { cleanupUninstalledUserState(home, {}) }
                assertEquals("uninstall-user-state", rejection.stage)
                assertTrue(Files.exists(lock))
            }
        }
    }

    @Test
    fun `unrecognized user state is protected`() {
        val home = home()
        val foreign =
            Files.writeString(Files.createDirectories(home.resolve(".kast")).resolve("notes.txt"), "protected")
        assertThrows<ManagementRejected> { cleanupUninstalledUserState(home, {}) }
        assertEquals("protected", Files.readString(foreign))
    }

    private fun home(): Path = Files.createDirectory(temporary.resolve("home")).toRealPath()

    private fun endpoint(home: Path): Path = Files.createDirectories(home.resolve(".kast/ide-hosted/${"a".repeat(32)}"))
}

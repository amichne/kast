package io.github.amichne.kast.appserver

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AppServerStatusTest {
    @Test
    fun `passive status reports absent service and empty registry without creating state`() =
        withPayload { root, kast ->
            val result =
                InstalledAppServerManager(
                        kast,
                        root,
                        mapOf("KAST_APP_SERVER_PUBLIC_ENDPOINT" to "private") + selectedBrokerJbr(root),
                    )
                    .execute(AppServerAction.Status, root)
            assertTrue(result is AppServerManagementResult.Completed, result.toString())
            val document = (result as AppServerManagementResult.Completed).document
            assertEquals(
                "unavailable",
                document.getValue("coordinator").jsonObject.getValue("state").jsonPrimitive.content,
            )
            assertEquals("empty", document.getValue("registry").jsonObject.getValue("state").jsonPrimitive.content)
            assertFalse(Files.exists(root.resolve("state")))
            assertFalse(Files.exists(root.resolve("config")))
            assertFalse(Files.exists(root.resolve(".codex")))
        }

    private fun withPayload(test: (Path, Path) -> Unit) {
        val root = Files.createTempDirectory(Path.of("/tmp").toRealPath(), "kast-s-").toRealPath()
        try {
            for (directory in listOf("bin", "lib", "share")) Files.createDirectory(root.resolve(directory))
            val kast = Files.writeString(root.resolve("bin/kast"), "#!/bin/sh\nexit 0\n")
            Files.setPosixFilePermissions(kast, PosixFilePermissions.fromString("rwx------"))
            test(root, kast)
        } finally {
            Files.walk(root).use { paths -> paths.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }
}

package io.github.amichne.kast.coordinator

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.condition.EnabledOnOs
import org.junit.jupiter.api.condition.OS

class SemanticServiceLocaleTest {
    @Test
    @EnabledOnOs(OS.LINUX)
    fun `a JVM with the coordinator environment can name a file outside ASCII`() = withCoordinatorPayload { root, _ ->
        val executable = root.resolve("share/kast/libexec/kast-management")
        val java = Path.of(System.getProperty("java.home"), "bin", "java")
        Files.createDirectories(executable.parent)
        Files.write(executable, listOf("#!/bin/sh", "exec '$java' -XshowSettings:properties -version"))
        Files.setPosixFilePermissions(executable, PosixFilePermissions.fromString("rwx------"))
        val command = checkNotNull(SemanticServiceLaunch.admit(root, root, emptyMap()))
        val settings = Files.createFile(root.resolve("settings"))
        val jvm = ProcessBuilder(command.arguments).redirectErrorStream(true).redirectOutput(settings.toFile()).start()
        assertEquals(0, jvm.waitFor())
        assertEquals(
            listOf("sun.jnu.encoding = UTF-8"),
            Files.readAllLines(settings).map { it.trim() }.filter { it.startsWith("sun.jnu.encoding") },
        )
    }
}

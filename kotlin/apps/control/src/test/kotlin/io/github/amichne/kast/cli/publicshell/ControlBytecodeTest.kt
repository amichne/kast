package io.github.amichne.kast.cli.publicshell

import java.io.DataInputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.jar.JarEntry
import java.util.jar.JarFile
import java.util.zip.ZipFile
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test

@Tag("public-launcher")
class ControlBytecodeTest {
    @Test
    fun `the staged Control classpath fits Java 21 and Kast libraries fit Java 17`() {
        val required = mutableSetOf("$KAST/cli/KastControlMain.class", "$KAST/kernel/Refinement.class")
        Files.newDirectoryStream(controlProduct().resolve("lib"), "*.jar").use { jars ->
            for (path in jars) checkJar(path, required)
        }
        assertTrue(required.isEmpty()) { "Missing Control classes: $required" }
    }

    private fun checkJar(path: Path, required: MutableSet<String>) {
        // Inspect the entries Java 21 would load, including overrides in multi-release dependencies.
        JarFile(path.toFile(), false, ZipFile.OPEN_READ, Runtime.Version.parse("21")).use { jar ->
            jar.versionedStream()
                .filter { it.name.endsWith(".class") }
                .forEach { entry ->
                    required.remove(entry.name)
                    checkVersion(jar, entry)
                }
        }
    }

    private fun checkVersion(jar: JarFile, entry: JarEntry) {
        val ceiling =
            when {
                !entry.name.startsWith("$KAST/") -> JAVA_21
                entry.name.startsWith("$KAST/cli/") -> JAVA_21
                entry.name.startsWith("$KAST/coordinator/") -> JAVA_21
                entry.name.startsWith("$KAST/distribution/cli/") -> JAVA_21
                else -> JAVA_17
            }
        DataInputStream(jar.getInputStream(entry)).use { input ->
            input.readInt() // Class file magic
            val minor = input.readUnsignedShort()
            val major = input.readUnsignedShort()
            assertTrue(major <= ceiling && minor != PREVIEW) {
                "${jar.name}!/${entry.realName} has version $major.$minor, expected at most $ceiling.0 without preview"
            }
        }
    }

    private companion object {
        const val KAST = "io/github/amichne/kast"
        const val JAVA_17 = 61
        const val JAVA_21 = 65
        const val PREVIEW = 0xffff
    }
}

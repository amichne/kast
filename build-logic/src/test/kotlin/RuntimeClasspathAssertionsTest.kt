import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class RuntimeClasspathAssertionsTest {
    @Test
    fun `required class entry is satisfied by a jar on the runtime classpath`(@TempDir runtimeLibs: Path) {
        writeJar(
            runtimeLibs.resolve("analysis-api.jar"),
            "io/github/amichne/kast/api/client/ServerLaunchOptions.class",
        )

        val missing = RuntimeClasspathAssertions.missingRequiredClassEntries(
            runtimeLibsDirectory = runtimeLibs,
            classpathEntries = listOf("analysis-api.jar"),
            requiredClassEntries = listOf("io/github/amichne/kast/api/client/ServerLaunchOptions.class"),
        )

        assertEquals(emptyList<String>(), missing)
    }

    @Test
    fun `required class entry is reported when no runtime jar contains it`(@TempDir runtimeLibs: Path) {
        writeJar(
            runtimeLibs.resolve("indexer.jar"),
            "io/github/amichne/kast/indexer/KastIndexerMainKt.class",
        )

        val missing = RuntimeClasspathAssertions.missingRequiredClassEntries(
            runtimeLibsDirectory = runtimeLibs,
            classpathEntries = listOf("indexer.jar"),
            requiredClassEntries = listOf("io/github/amichne/kast/api/client/ServerLaunchOptions.class"),
        )

        assertEquals(listOf("io/github/amichne/kast/api/client/ServerLaunchOptions.class"), missing)
    }

    @Test
    fun `missing platform Kotlin class is reported from platform plugin jars`(@TempDir pluginLibs: Path) {
        writeJar(
            pluginLibs.resolve("jps/kotlin-jps-plugin.jar"),
            "org/jetbrains/kotlin/jps/build/KotlinBuilder.class",
        )

        val missing = RuntimeClasspathAssertions.missingRequiredClassEntries(
            runtimeLibsDirectory = pluginLibs,
            classpathEntries = listOf("jps/kotlin-jps-plugin.jar"),
            requiredClassEntries = listOf(
                "org/jetbrains/kotlin/jps/build/KotlinBuilder.class",
                "org/jetbrains/kotlin/cli/common/arguments/Freezable.class",
            ),
        )

        assertEquals(
            listOf("org/jetbrains/kotlin/cli/common/arguments/Freezable.class"),
            missing,
        )
    }

    private fun writeJar(
        path: Path,
        vararg entryNames: String,
    ) {
        Files.createDirectories(path.parent)
        ZipOutputStream(Files.newOutputStream(path)).use { output ->
            entryNames.forEach { entryName ->
                output.putNextEntry(ZipEntry(entryName))
                output.write(byteArrayOf(0))
                output.closeEntry()
            }
        }
    }
}

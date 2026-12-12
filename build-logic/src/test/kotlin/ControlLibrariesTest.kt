import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ControlLibrariesTest {
    @TempDir lateinit var root: Path

    @Test
    fun `both stages replace old read-only copies without changing the dependency`() {
        root.resolve("settings.gradle.kts").writeText("""rootProject.name = "test-staging" """)
        root.resolve("build.gradle.kts").writeText(
            """
            import support.ControlLibraryLayout
            import support.copyControlLibraries

            plugins { id("kast.module-facts") }

            val assembleLibraries = tasks.register<Sync>("assembleLibraries") {
                into(layout.buildDirectory.dir("libraries"))
                copyControlLibraries(files("cache/example.jar"), ControlLibraryLayout.LIBRARIES)
            }
            tasks.register<Sync>("stageProduct") {
                into(layout.buildDirectory.dir("product"))
                copyControlLibraries(files(assembleLibraries), ControlLibraryLayout.PRODUCT)
                from("launch") { filePermissions { unix("755") } }
            }
            """.trimIndent(),
        )
        root.resolve("launch").writeText("launch")
        val dependency = readOnly("cache", "input")
        val copies = listOf(readOnly("build/libraries", "old"), readOnly("build/product/lib", "old"))
        repeat(2) { run ->
            val result = GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
                .withArguments("stageProduct", "--rerun-tasks", "--configuration-cache", "--offline", "--console=plain")
                .build()
            if (run > 0) assertTrue("Reusing configuration cache" in result.output, result.output)
            assertEquals("input", dependency.readText())
            assertEquals("r--------", PosixFilePermissions.toString(Files.getPosixFilePermissions(dependency)))
            for (copy in copies) {
                assertEquals("input", copy.readText())
                assertEquals("rw-r--r--", PosixFilePermissions.toString(Files.getPosixFilePermissions(copy)))
            }
            assertTrue(Files.isExecutable(root.resolve("build/product/launch")))
        }
    }

    private fun readOnly(parent: String, content: String): Path {
        val path = root.resolve(parent).createDirectories().resolve("example.jar")
        path.writeText(content)
        return Files.setPosixFilePermissions(path, PosixFilePermissions.fromString("r--------"))
    }
}

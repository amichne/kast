package support.architecture.layout

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ProjectLocationTest {
    @TempDir lateinit var root: Path

    @Test
    fun `a remap cannot hide a reserved name`() {
        val result = runner(":engine:build", "clean").buildAndFail()
        assertTrue(result.output.contains("Reserved project name 'build' in :engine:build"), result.output)
    }

    @Test
    fun `a legal name cannot hide a remap into a build directory`() {
        val result = runner(":engine:feature", "other/build/source").buildAndFail()
        assertTrue(result.output.contains("Reserved output directory in :engine:feature at other/build/source"), result.output)
    }

    @Test
    fun `nearby names and a build script are legal`() {
        val result = runner(":engine:build-logic", "engine/buildSrc").build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":help")?.outcome)
    }

    @Test
    fun `remapped projects and grouping parents survive configuration cache reuse`() {
        fixture(":engine:feature", "jvm/service", "println 'parentDir: ' + project(':engine').projectDir")
        root.resolve("jvm/service/build.gradle.kts").writeText("""println("projectDir: " + projectDir)""")
        val first = runner(":engine:feature:help").build()
        // Gradle prints canonical paths. A temporary directory can sit behind a symbolic link, as on macOS.
        val canonical = root.toRealPath()
        assertTrue(first.output.contains("projectDir: ${canonical.resolve("jvm/service")}"), first.output)
        assertTrue(first.output.contains("parentDir: ${canonical.resolve("logical")}"), first.output)
        val second = runner(":engine:feature:help").build()
        assertTrue(second.output.contains("Reusing configuration cache"), second.output)
    }

    @Test
    fun `grouping parents cannot own a source tree or a build script`() {
        fixture(":engine:feature", "jvm/service")
        val parent = root.resolve("logical")
        parent.resolve("src").createDirectories()
        val fromSource = runner().buildAndFail()
        assertTrue(fromSource.output.contains("Grouping project :engine"), fromSource.output)
        java.nio.file.Files.delete(parent.resolve("src"))
        parent.resolve("build.gradle").writeText("")
        val fromScript = runner().buildAndFail()
        assertTrue(fromScript.output.contains("Grouping project :engine"), fromScript.output)
    }

    @Test
    fun `settings rejects an unregistered project and a late remap`() {
        fixture(":engine:feature", "jvm/service", "include ':extra'")
        root.resolve("extra").createDirectories()
        val extra = runner().buildAndFail()
        assertTrue(extra.output.contains("Unmapped project :extra"), extra.output)
        fixture(":engine:feature", "jvm/service", "project(':engine:feature').projectDir = file('extra')")
        val remapped = runner().buildAndFail()
        assertTrue(remapped.output.contains("Inventory directory mismatch for :engine:feature"), remapped.output)
    }

    @Test
    fun `production projects require a build script`() {
        fixture(":engine:feature", "jvm/service")
        java.nio.file.Files.delete(root.resolve("jvm/service/build.gradle.kts"))
        val result = runner().buildAndFail()
        assertTrue(result.output.contains("Missing build.gradle.kts for :engine:feature"), result.output)
    }

    private fun runner(name: String, location: String): GradleRunner {
        fixture(name, location)
        return runner()
    }

    private fun fixture(name: String, location: String, extra: String = "") {
        root.resolve("logical").createDirectories()
        root.resolve("gradle").createDirectories().resolve("projects.tsv").writeText(
            "kind\tid\tdirectory\tcapability\trole\n" +
                "parent\t:engine\tlogical\t-\t-\n" +
                "boundary\t$name\t$location\tengine\tCONTRACT\n",
        )
        root.resolve(location).createDirectories().resolve("build.gradle.kts").writeText("")
        root.resolve("settings.gradle").writeText(
            """
            plugins { id 'kast.project-layout' }
            rootProject.name = 'guard'
            $extra
            """.trimIndent(),
        )
    }

    private fun runner(task: String = "help"): GradleRunner {
        return GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
            .withArguments(task, "--isolated-projects", "--console=plain", "--no-watch-fs", "--offline")
    }
}

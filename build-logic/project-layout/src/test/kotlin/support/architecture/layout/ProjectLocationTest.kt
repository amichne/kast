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

    private fun runner(name: String, location: String): GradleRunner {
        root.resolve("engine").createDirectories()
        root.resolve(location).createDirectories().resolve("build.gradle.kts").writeText("")
        root.resolve("settings.gradle").writeText(
            """
            plugins { id 'kast.project-layout' }
            rootProject.name = 'guard'
            include '$name'
            project('$name').projectDir = file('$location')
            """.trimIndent(),
        )
        return GradleRunner.create().withProjectDir(root.toFile()).withPluginClasspath()
            .withArguments("help", "--isolated-projects", "--console=plain", "--no-watch-fs", "--offline")
    }
}

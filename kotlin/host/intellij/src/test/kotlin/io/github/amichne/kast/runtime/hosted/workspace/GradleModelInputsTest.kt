package io.github.amichne.kast.runtime.hosted.workspace

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path
import org.jetbrains.plugins.gradle.settings.GradleProjectSettings
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class GradleModelInputsTest {
    private val inputs =
        GradleModelInputs(
            listOf("/w/gradle/libs.versions.toml", "/w/mod/gradle.properties", "/home/gradle.properties").map(Path::of)
        )

    @Test
    fun `an input and each directory that can hold it affect the model`() {
        val paths =
            listOf(
                "/w/gradle/libs.versions.toml",
                "/w/gradle",
                "/w/mod",
                "/home/gradle.properties",
                "/w/gradle/other.toml",
                "/w/mod/src",
                "/w/gradle.properties",
                "/w/gradle/libs.versions.toml.orig",
            )
        assertEquals(paths.take(4), paths.filter(inputs::affectedBy))
    }

    @Test
    fun `only inputs outside the workspace need their own refresh`() {
        val root =
            when (val admitted = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/w"))) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> error("Fixture rejected: ${admitted.failure}")
            }
        assertEquals(listOf(Path.of("/home/gradle.properties")), inputs.outside(root))
    }

    @Test
    fun `each linked module can have its own properties, catalog and lock file before the files exist`() {
        val build = GradleProjectSettings("/w").apply { setModules(setOf("/w", "/w/mod")) }
        val listed = conventionalGradleInputs(build, Path.of("/home")).map(Path::toString)
        val names = listOf("gradle.properties", "local.properties", "gradle/libs.versions.toml", "gradle.lockfile")
        assertTrue(listed.containsAll(names.flatMap { listOf("/w/$it", "/w/mod/$it") }))
        assertEquals(listOf("/home/init.gradle.kts"), listed.filterNot { it.startsWith("/w/") })
    }
}

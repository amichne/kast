package io.github.amichne.kast.workspace.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class GradleProjectPathTest {
    @Test
    fun `a project name that Gradle accepts is a project path`() {
        val paths = listOf(":", ":app", ":app:core-api_2.0", ":módulo", ":my module:コア", ":a+b@(c)")
        assertEquals(paths, paths.filter { GradleProjectPath.parse(it) is Refinement.Refined })
    }

    @Test
    fun `text that is no Gradle project path is rejected`() {
        val invalid = listOf("", "app", "::", ":app:", ":app::core", ":a/b", ":a\\b", ":a*", ":a\nb", ": ")
        assertEquals(
            invalid.map { Refinement.Rejected(GradleProjectPathFailure.INVALID) },
            invalid.map(GradleProjectPath::parse),
        )
    }
}

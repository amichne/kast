package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.plugins.gradle.model.DefaultExternalProject
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceDirectorySet
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** An Android import makes modules for one build variant. The saved model still names the source of the others. */
class UnreadSourceSetCaptureTest {
    @Test
    fun `a declared source set without a module is unread, and only its directories that exist count`(
        @TempDir temporary: Path
    ) {
        val directory = temporary.toRealPath()
        val main = Files.createDirectories(directory.resolve("app/src/main/kotlin"))
        val release = Files.createDirectories(directory.resolve("app/src/release/kotlin"))
        val testRelease = Files.createDirectories(directory.resolve("app/src/testRelease/kotlin"))
        val resources = Files.createDirectories(directory.resolve("app/src/release/res"))
        val imported = sourceSet("debug", ExternalSystemSourceType.SOURCE to main)
        val project =
            project(
                directory.resolve("app"),
                imported,
                sourceSet(
                    "release",
                    ExternalSystemSourceType.SOURCE to release,
                    ExternalSystemSourceType.RESOURCE to resources,
                ),
                sourceSet("staging", ExternalSystemSourceType.SOURCE to directory.resolve("app/src/staging/kotlin")),
                sourceSet("testRelease", ExternalSystemSourceType.TEST to testRelease),
            )
        val module =
            gradleModule(
                name = "app.debug",
                build = directory.toString(),
                project = "$directory/app",
                externalId = ":app:debug",
            )
        val root = refined(CanonicalWorkspaceRoot.fromCanonicalPath(directory))

        val scope =
            refined(
                NamedGradleModuleScopeCapture(gradleProjectIndex(root, listOf(project)))
                    .capture(
                        modules = listOf(module),
                        sourceSetsFor = { mapOf("debug" to imported) },
                        sourceFolders = { listOf(sourceFolder(main)) },
                    )
            )

        assertEquals(listOf(main.toString()), scope.model.sourceRoots.map { it.sourceRoot.value })
        assertEquals(
            listOf(
                release.toString() to WorkspaceSourceRootKind.PRODUCTION,
                testRelease.toString() to WorkspaceSourceRootKind.TEST,
            ),
            scope.unreadDirectories().roots.map { it.sourceRoot.value to it.sourceKind },
        )
    }

    private fun <T> refined(result: Refinement<T, *>): T =
        when (result) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> error("Expected a value: ${result.failure}")
        }

    private fun project(directory: Path, vararg sourceSets: DefaultExternalSourceSet) =
        DefaultExternalProject().apply {
            projectDir = directory.toFile()
            path = ":app"
            name = "app"
            sourceSetModel.sourceSets = sourceSets.associateBy { it.name }
        }

    private fun sourceSet(
        name: String,
        vararg sources: Pair<ExternalSystemSourceType, Path>,
    ): DefaultExternalSourceSet {
        val sourceSet = DefaultExternalSourceSet()
        sourceSet.name = name
        for ((type, directory) in sources) {
            val directories = DefaultExternalSourceDirectorySet()
            directories.srcDirs = setOf(directory.toFile())
            sourceSet.addSource(type, directories)
        }
        return sourceSet
    }
}

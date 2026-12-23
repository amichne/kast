package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ModuleData
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import java.nio.file.Path
import org.jetbrains.plugins.gradle.model.DefaultExternalProject
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceDirectorySet
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceSet
import org.jetbrains.plugins.gradle.model.data.GradleSourceSetData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test

/**
 * A module without `src/test` still has a Gradle test source set, but IDEA gives its module no source folder. The owned
 * roots must survive the import, or source created there later looks unowned and an answer that omits it looks
 * complete.
 */
class VacantSourceSetCaptureTest {
    private val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
    private val code = Path.of("/workspace/app/src/main/kotlin")
    private val testKotlin = Path.of("/workspace/app/src/test/kotlin")
    private val testJava = Path.of("/workspace/app/src/test/java")
    private val main = module("app.main", ":app:main")
    private val test = module("app.test", ":app:test")
    private val holder = module("app", ":app")
    private val project =
        DefaultExternalProject().apply {
            projectDir = Path.of("/workspace/app").toFile()
            path = ":app"
        }

    @Test
    fun `a source set without folders at import keeps its roots as unadmitted owners outside the model`() {
        val scope = capture(testRoots = setOf(testKotlin, testJava))

        assertEquals(listOf(code.toString()), scope.model.sourceRoots.map { it.sourceRoot.value })
        assertEquals(
            listOf(testJava to WorkspaceSourceRootKind.TEST, testKotlin to WorkspaceSourceRootKind.TEST),
            scope.vacantRoots.map { Path.of(it.sourceRoot.value) to it.sourceKind },
        )
        assertFalse(scope.contains(testKotlin.resolve("T.kt"), SymbolDiscoverySourceSets.All))
        // A restarted Host compares these with the disk, so new source there makes the saved import stale.
        val admission = ImportedSourceRootAdmission(scope)
        assertEquals(scope.vacantRoots, admission.unadmitted)
        assertEquals(scope.model.sourceRoots + scope.vacantRoots, admission.owners)
    }

    @Test
    fun `a directory that a populated source set declares, or one outside the workspace, is not vacant`() {
        assertEquals(emptyList<Any>(), capture(testRoots = setOf(code, Path.of("/elsewhere/src"))).vacantRoots)
    }

    @Test
    fun `an incoherent vacant source set leaves the populated scope as it was`() {
        val scope = capture(testRoots = setOf(testKotlin), declaredName = "other")

        assertEquals(listOf(code.toString()), scope.model.sourceRoots.map { it.sourceRoot.value })
        assertEquals(emptyList<Any>(), scope.vacantRoots)
    }

    private fun capture(testRoots: Set<Path>, declaredName: String = "test"): NamedGradleSourceScope {
        val result =
            NamedGradleModuleScopeCapture(gradleProjectIndex(root, listOf(project)))
                .capture(
                    listOf(holder, main, test),
                    { module ->
                        when (module) {
                            main -> mapOf("main" to sources("main", ExternalSystemSourceType.SOURCE, setOf(code)))
                            test -> mapOf(declaredName to sources("test", ExternalSystemSourceType.TEST, testRoots))
                            else -> error("A project module must not read a source set")
                        }
                    },
                    { module -> if (module === main) listOf(sourceFolder(code)) else emptyList() },
                    { module ->
                        if (module === holder) projectNode() else sourceSetNode(module.name.substringAfter('.'))
                    },
                )
        return when (result) {
            is Refinement.Refined -> result.value
            is Refinement.Rejected -> error("Expected a scope: ${result.failure}")
        }
    }

    private fun sources(name: String, type: ExternalSystemSourceType, roots: Set<Path>) =
        DefaultExternalSourceSet().apply {
            this.name = name
            addSource(type, DefaultExternalSourceDirectorySet().apply { srcDirs = roots.map(Path::toFile).toSet() })
        }

    private fun module(name: String, id: String) = gradleModule(name, "/workspace", "/workspace/app", externalId = id)

    private fun projectNode(): DataNode<ModuleData> =
        DataNode(
            ProjectKeys.MODULE,
            ModuleData(":app", ProjectSystemId("GRADLE"), "JAVA_MODULE", "app", "/workspace/app", "/workspace/app"),
            null,
        )

    private fun sourceSetNode(name: String): DataNode<GradleSourceSetData> =
        projectNode()
            .createChild(
                GradleSourceSetData.KEY,
                GradleSourceSetData(
                    ":app:$name",
                    "JAVA_MODULE",
                    ":app:$name",
                    "app.$name",
                    "/workspace/app",
                    "/workspace/app",
                ),
            )
}

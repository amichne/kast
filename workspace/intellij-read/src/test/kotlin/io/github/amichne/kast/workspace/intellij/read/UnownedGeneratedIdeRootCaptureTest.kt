package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import java.nio.file.Path
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.plugins.gradle.model.DefaultExternalProject
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceDirectorySet
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceSet
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * IDEA's Gradle import adds a `JavaCompile` annotation-processor output folder to the module as a generated source
 * root, while no Gradle source set declares it. Module capture records it outside the named scope.
 */
class UnownedGeneratedIdeRootCaptureTest {
    private val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
    private val code = Path.of("/workspace/app/src/main/java")
    private val processor = Path.of("/workspace/app/build/generated/sources/annotationProcessor/java/main")
    private val processorTest = Path.of("/workspace/app/build/generated/sources/annotationProcessor/java/test")
    private val main = gradleModule("app.main", "/workspace", "/workspace/app")
    private val model =
        DefaultExternalProject().apply {
            projectDir = Path.of("/workspace/app").toFile()
            path = ":app"
        }
    private val sources =
        DefaultExternalSourceSet().apply {
            name = "main"
            addSource(
                ExternalSystemSourceType.SOURCE,
                DefaultExternalSourceDirectorySet().apply { srcDirs = setOf(code.toFile()) },
            )
        }

    @Test
    fun `present and absent annotation processor output is recorded and excluded`() {
        val counts = mutableMapOf<IntellijReadCounter, Int>()
        val observation =
            object : IntellijReadObservation by IntellijReadObservation.None {
                override fun count(counter: IntellijReadCounter, contributor: IntellijReadContributor, amount: Int) {
                    counts[counter] = counts.getOrDefault(counter, 0) + amount
                }
            }
        val result =
            NamedGradleModuleScopeCapture(gradleProjectIndex(root, listOf(model)), observation)
                .capture(
                    listOf(main),
                    { mapOf("main" to sources) },
                    {
                        listOf(
                            sourceFolder(code),
                            sourceFolder(processor, generated = true),
                            sourceFolder(
                                processorTest,
                                available = false,
                                rootType = JavaSourceRootType.TEST_SOURCE,
                                generated = true,
                            ),
                        )
                    },
                )
        val scope = assertInstanceOf(Refinement.Refined::class.java, result).value as NamedGradleSourceScope
        assertEquals(
            listOf(
                UnownedGeneratedIdeRoot(evidence(processorTest), WorkspaceSourceRootKind.TEST),
                UnownedGeneratedIdeRoot(evidence(processor), WorkspaceSourceRootKind.PRODUCTION),
            ),
            scope.unownedGeneratedRoots,
        )
        assertEquals(2, counts[IntellijReadCounter.SOURCE_ROOTS_UNOWNED_GENERATED])
        assertEquals(listOf(code.toString()), scope.model.sourceRoots.map { it.sourceRoot.value })
        assertTrue(scope.contains(code.resolve("Known.java"), SymbolDiscoverySourceSets.All))
        assertFalse(scope.contains(processor.resolve("\$Known\$Definition.java"), SymbolDiscoverySourceSets.All))
    }

    @Test
    fun `undeclared absent roots not proven generated keep the ownership rejection`() {
        val unowned = Path.of("/workspace/app/build/elsewhere")
        for (folder in
            listOf(
                sourceFolder(unowned, available = false),
                sourceFolder(unowned, available = false, resource = true),
            )) {
            assertEquals(
                Refinement.Rejected(
                    NamedGradleSourceScopeFailure.RootMapping(
                        IdeRootMappingFailure.GradleOwnerMissing(evidence(unowned))
                    )
                ),
                NamedGradleModuleScopeCapture(gradleProjectIndex(root, listOf(model)))
                    .capture(listOf(main), { mapOf("main" to sources) }, { listOf(sourceFolder(code), folder) }),
            )
        }
    }

    private fun evidence(path: Path) =
        IdeSourceRootEvidence(BoundedModuleName.observe("app.main"), BoundedSourceRootIdentity.observe("file://$path"))
}

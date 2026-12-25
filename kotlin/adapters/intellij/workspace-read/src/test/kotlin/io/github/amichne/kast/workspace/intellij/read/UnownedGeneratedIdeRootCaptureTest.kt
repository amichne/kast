package io.github.amichne.kast.workspace.intellij.read

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.ProjectSystemId
import com.intellij.openapi.externalSystem.model.project.ContentRootData
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ModuleData
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Path
import org.jetbrains.jps.model.java.JavaSourceRootType
import org.jetbrains.plugins.gradle.model.DefaultExternalProject
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceDirectorySet
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceSet
import org.jetbrains.plugins.gradle.model.data.AnnotationProcessingData
import org.jetbrains.plugins.gradle.model.data.GradleSourceSetData
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/**
 * IDEA's Gradle import adds a `JavaCompile` annotation-processor output folder to the module as a generated source
 * root, while no Gradle source set declares it among its directories. The imported annotation-processing model on the
 * module's own source-set node assigns it to that source set; absent generated roots stay recorded exclusions.
 */
class UnownedGeneratedIdeRootCaptureTest {
    private val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
    private val code = Path.of("/workspace/app/src/main/java")
    private val processor = Path.of("/workspace/app/build/generated/sources/annotationProcessor/java/main")
    private val processorTest = Path.of("/workspace/app/build/generated/sources/annotationProcessor/java/test")
    private val main = gradleModule("app.main", "/workspace", "/workspace/app", externalId = ":app:main")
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
    private val folders = {
        listOf(
            sourceFolder(code),
            sourceFolder(processor, generated = true),
            sourceFolder(processorTest, available = false, rootType = JavaSourceRootType.TEST_SOURCE, generated = true),
        )
    }

    @Test
    fun `annotation processor output is owned by its source set and reached only by generated-source reads`() {
        val counts = mutableMapOf<IntellijReadCounter, Int>()
        val observation =
            object : IntellijReadObservation by IntellijReadObservation.None {
                override fun count(counter: IntellijReadCounter, contributor: IntellijReadContributor, amount: Int) {
                    counts[counter] = counts.getOrDefault(counter, 0) + amount
                }
            }
        val scope = capture(sourceSetNode(output(processor), output(processorTest, test = true)), observation).value()
        val owned = scope.model.sourceRoots.associate { it.sourceRoot.value to (it.sourceSet.value to it.provenance) }
        assertEquals(
            mapOf(
                code.toString() to ("main" to WorkspaceSourceRootProvenance.AUTHORED),
                processor.toString() to ("main" to WorkspaceSourceRootProvenance.GENERATED),
            ),
            owned,
        )
        assertEquals(
            listOf(UnownedGeneratedIdeRoot(evidence(processorTest), WorkspaceSourceRootKind.TEST)),
            scope.unownedGeneratedRoots,
        )
        assertEquals(1, counts[IntellijReadCounter.SOURCE_ROOTS_ANNOTATION_PROCESSOR])
        assertEquals(1, counts[IntellijReadCounter.SOURCE_ROOTS_UNOWNED_GENERATED])
        val generated = processor.resolve("\$Known\$Definition.java")
        val all = SymbolDiscoverySourceSets.All
        assertFalse(scope.contains(generated, all))
        assertTrue(scope.contains(generated, all, generatedSources = SymbolGeneratedSourcePolicy.INCLUDE))
        assertTrue(scope.contains(code.resolve("Known.java"), all))
        assertTrue(
            scope.contains(code.resolve("Known.java"), all, generatedSources = SymbolGeneratedSourcePolicy.INCLUDE)
        )
    }

    @Test
    fun `a present generated root without annotation processor evidence from the module's own node rejects`() {
        val foreign = sourceSetNode(output(processor), id = ":other:main")
        for (node in listOf(null, sourceSetNode(), foreign)) {
            assertEquals(
                NamedGradleSourceScopeFailure.RootMapping(
                    IdeRootMappingFailure.GradleOwnerMissing(evidence(processor))
                ),
                capture(node).failure(),
            )
        }
    }

    @Test
    fun `annotation processor output of the other source kind rejects as a classification mismatch`() {
        val failure = capture(sourceSetNode(output(processor, test = true))).failure()
        val mapping = assertInstanceOf(NamedGradleSourceScopeFailure.RootMapping::class.java, failure)
        val mismatch = assertInstanceOf(IdeRootMappingFailure.RootClassificationMismatch::class.java, mapping.cause)
        assertEquals(evidence(processor), mismatch.evidence)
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

    @Test
    fun `a declared root that the import marks as generated is generated`() {
        val ksp = Path.of("/workspace/app/build/generated/ksp/main/java")
        val directories = DefaultExternalSourceDirectorySet()
        directories.srcDirs = setOf(code.toFile(), ksp.toFile())
        val declared = DefaultExternalSourceSet()
        declared.name = "main"
        declared.addSource(ExternalSystemSourceType.SOURCE, directories)
        val node = sourceSetNode()
        node.createChild(
            ProjectKeys.CONTENT_ROOT,
            ContentRootData(ProjectSystemId("GRADLE"), "/workspace/app").apply {
                storePath(ExternalSystemSourceType.SOURCE, code.toString())
                storePath(ExternalSystemSourceType.SOURCE_GENERATED, ksp.toString())
            },
        )
        fun captured(imported: DataNode<out ModuleData>) =
            NamedGradleModuleScopeCapture(gradleProjectIndex(root, listOf(model)))
                .capture(
                    modules = listOf(main),
                    sourceSetsFor = { mapOf("main" to declared) },
                    sourceFolders = { listOf(sourceFolder(code), sourceFolder(ksp, generated = true)) },
                    kotlinSourceSetNode = { imported },
                )

        assertEquals(
            mapOf(code to WorkspaceSourceRootProvenance.AUTHORED, ksp to WorkspaceSourceRootProvenance.GENERATED),
            captured(node).value().model.sourceRoots.associate { Path.of(it.sourceRoot.value) to it.provenance },
        )
        assertInstanceOf(NamedGradleSourceScopeFailure.RootMapping::class.java, captured(sourceSetNode()).failure())
    }

    private fun capture(
        node: DataNode<out ModuleData>?,
        observation: IntellijReadObservation = IntellijReadObservation.None,
    ) =
        NamedGradleModuleScopeCapture(gradleProjectIndex(root, listOf(model)), observation)
            .capture(listOf(main), { mapOf("main" to sources) }, { folders() }, { node })

    private fun output(path: Path, test: Boolean = false) =
        AnnotationProcessingData.AnnotationProcessorOutput(path.toString(), test)

    private fun sourceSetNode(
        vararg outputs: AnnotationProcessingData.AnnotationProcessorOutput,
        id: String = ":app:main",
    ): DataNode<GradleSourceSetData> {
        val module =
            DataNode(
                ProjectKeys.MODULE,
                ModuleData(":app", ProjectSystemId("GRADLE"), "JAVA_MODULE", "app", "/workspace/app", "/workspace/app"),
                null,
            )
        return module
            .createChild(
                GradleSourceSetData.KEY,
                GradleSourceSetData(id, "JAVA_MODULE", id, "app.main", "/workspace/app", "/workspace/app"),
            )
            .apply {
                if (outputs.isNotEmpty()) {
                    val processing =
                        createChild(
                            AnnotationProcessingData.KEY,
                            AnnotationProcessingData.create(emptyList(), emptyList()),
                        )
                    for (output in outputs) processing.createChild(AnnotationProcessingData.OUTPUT_KEY, output)
                }
            }
    }

    private fun evidence(path: Path) =
        IdeSourceRootEvidence(BoundedModuleName.observe("app.main"), BoundedSourceRootIdentity.observe("file://$path"))

    private fun <V, F> Refinement<V, F>.value(): V =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Expected refinement: $failure")
        }

    private fun <V, F> Refinement<V, F>.failure(): F =
        when (this) {
            is Refinement.Refined -> error("Expected rejection")
            is Refinement.Rejected -> failure
        }
}

package io.github.amichne.kast.symbol.intellij

import com.intellij.openapi.module.Module
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectory
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryConstraint
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryObserver
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryDirectoryPresence
import io.github.amichne.kast.symbol.contract.SymbolDiscoverySourceSets
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSearchScopeRequest
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelFailure
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import io.github.amichne.kast.workspace.contract.WorkspaceSourceSetName
import io.github.amichne.kast.workspace.intellij.read.IntellijReadContributor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A scope that selects no source is rejected with its own cause; an empty answer under it would be vacuous. */
class IntellijSearchScopeVacuityTest {
    @Test
    fun `source-set names absent from the model reject instead of proving absence`() {
        val model = model(boundary())
        val absent =
            SymbolDiscoveryConstraints(
                directory = null,
                packageName = null,
                sourceSets =
                    SymbolDiscoverySourceSets.Exact.from(setOf(WorkspaceSourceSetName.parse("nonexistent").refined()))
                        .refined(),
            )
        val observation = CountingObservation()
        val compiler = IntellijSearchScopeCompiler(absent, observation = observation)
        val result =
            compiler.compile(
                request(model)
                    .copy(
                        scope =
                            SymbolSearchScope.Workspace(
                                SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                                SymbolGeneratedSourcePolicy.EXCLUDE,
                                SymbolLibraryPolicy.INCLUDE,
                            )
                    ),
                compiled(model),
                ALL_FILES,
                { IntellijVirtualFilePath.classify(Path.of("/workspace/app/src/main/kotlin/Main.kt")) },
                { IntellijLibraryMembership.LIBRARY },
            )
        assertEquals(
            setOf(IntellijSearchScopeFailure.SourceSetsNotInModel),
            (result as IntellijSearchScopeCompilation.Rejected).failures,
        )
        assertEquals(
            mapOf(IntellijReadCounter.SCOPE_REJECTED_SOURCE_SETS_NOT_IN_MODEL to 1),
            observation.scopeCounts(),
        )
    }

    @Test
    fun `policy excluded and unavailable models reject with their own cause`() {
        val model = model(boundary())
        val compiler = IntellijSearchScopeCompiler(directoryObserver = EveryDirectoryPresent)
        val excluded = model(boundary(provenance = WorkspaceSourceRootProvenance.GENERATED))
        val unavailable =
            WorkspaceSearchScopeModel.compile(
                workspaceRoot(),
                ImportedWorkspaceModelState.INCOMPLETE,
                emptyList(),
            )
        val testOnly =
            request(model)
                .copy(
                    scope =
                        SymbolSearchScope.Workspace(
                            SymbolSourceKindPolicy.TEST_ONLY,
                            SymbolGeneratedSourcePolicy.INCLUDE,
                            SymbolLibraryPolicy.EXCLUDE,
                        )
                )
        for ((request, modelCompilation, expected) in
            listOf(
                Triple(request(excluded), compiled(excluded), IntellijSearchScopeFailure.NoReadableSourceRoots),
                Triple(
                    request(model),
                    unavailable,
                    IntellijSearchScopeFailure.ProjectModelRejected(
                        setOf(WorkspaceSearchScopeModelFailure.MODEL_INCOMPLETE)
                    ),
                ),
                Triple(testOnly, compiled(model), IntellijSearchScopeFailure.NoReadableSourceRoots),
            )) {
            val result =
                compiler.compile(
                    request,
                    modelCompilation,
                    ALL_FILES,
                    { IntellijVirtualFilePath.Unavailable },
                    { IntellijLibraryMembership.NOT_LIBRARY },
                )
            assertEquals(setOf(expected), (result as IntellijSearchScopeCompilation.Rejected).failures)
        }
    }

    @Test
    fun `directory restriction outside every imported source root rejects instead of proving absence`() {
        val observation = CountingObservation()
        // These directories meet no imported root, so no source lies there.
        val outside =
            listOf(
                directoryScope("org.example.app", SymbolDiscoveryContainment.DESCENDANTS, observation),
                directoryScope("org/example/app", SymbolDiscoveryContainment.DESCENDANTS, observation),
                directoryScope("app/src/main/java", SymbolDiscoveryContainment.DESCENDANTS, observation),
                directoryScope("app/src", SymbolDiscoveryContainment.DIRECT, observation),
                directoryScope("app/build.gradle.kts", SymbolDiscoveryContainment.DESCENDANTS, observation),
            )
        for (result in outside) {
            assertEquals(
                setOf(IntellijSearchScopeFailure.DirectoryOutsideSourceRoots),
                (result as IntellijSearchScopeCompilation.Rejected).failures,
            )
        }
        val admitted =
            listOf(
                directoryScope("app", SymbolDiscoveryContainment.DESCENDANTS, observation),
                directoryScope("app/src/main/kotlin/demo", SymbolDiscoveryContainment.DESCENDANTS, observation),
                directoryScope("app/src/main/kotlin", SymbolDiscoveryContainment.DIRECT, observation),
                directoryScope("app/src/test/kotlin/demo/missing", SymbolDiscoveryContainment.DIRECT, observation),
            )
        for (result in admitted) {
            assertTrue(result is IntellijSearchScopeCompilation.Compiled, result.toString())
        }
        assertEquals(
            mapOf(IntellijReadCounter.SCOPE_REJECTED_DIRECTORY_OUTSIDE_SOURCE_ROOTS to outside.size),
            observation.scopeCounts(),
        )
    }

    @Test
    fun `directory restriction inside only excluded source roots names them instead of claiming no source`() {
        val observation = CountingObservation()
        // These meet imported roots that the policy leaves out, so their sources are unread, not absent.
        val excluded =
            listOf(
                directoryScope(
                    "app/src/test/kotlin",
                    SymbolDiscoveryContainment.DESCENDANTS,
                    observation,
                    SymbolSourceKindPolicy.PRODUCTION_ONLY,
                ),
                directoryScope(
                    "app/build/generated/ksp/main/kotlin/demo",
                    SymbolDiscoveryContainment.DESCENDANTS,
                    observation,
                ),
            )
        for (result in excluded) {
            assertEquals(
                setOf(IntellijSearchScopeFailure.DirectoryInExcludedSourceRoots),
                (result as IntellijSearchScopeCompilation.Rejected).failures,
            )
        }
        assertEquals(
            mapOf(IntellijReadCounter.SCOPE_REJECTED_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS to excluded.size),
            observation.scopeCounts(),
        )
    }

    @Test
    fun `a directory that does not exist rejects as absent wherever it would lie among the roots`() {
        val observation = CountingObservation()
        val asked = mutableListOf<Path>()
        val nothingExists = SymbolDiscoveryDirectoryObserver { path ->
            asked.add(path)
            SymbolDiscoveryDirectoryPresence.ABSENT
        }
        // Inside a readable root, inside an excluded root, and outside every root: the same correctable cause.
        val absent =
            listOf("app/src/main/kotlin/demo/typo", "app/build/generated/ksp/main/kotlin/typo", "typo").map {
                directoryScope(
                    it,
                    SymbolDiscoveryContainment.DESCENDANTS,
                    observation,
                    directoryObserver = nothingExists,
                )
            }
        for (result in absent) {
            assertEquals(
                setOf(IntellijSearchScopeFailure.DirectoryAbsent),
                (result as IntellijSearchScopeCompilation.Rejected).failures,
            )
        }
        assertEquals(
            listOf(
                    "/workspace/app/src/main/kotlin/demo/typo",
                    "/workspace/app/build/generated/ksp/main/kotlin/typo",
                    "/workspace/typo",
                )
                .map(Path::of),
            asked,
        )
        assertEquals(
            mapOf(IntellijReadCounter.SCOPE_REJECTED_DIRECTORY_ABSENT to absent.size),
            observation.scopeCounts(),
        )
    }

    /** One authored production root, one authored test root and one generated production root. */
    private fun directoryScope(
        directory: String,
        containment: SymbolDiscoveryContainment,
        observation: CountingObservation,
        sourceKinds: SymbolSourceKindPolicy = SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
        directoryObserver: SymbolDiscoveryDirectoryObserver = EveryDirectoryPresent,
    ): IntellijSearchScopeCompilation {
        val model =
            model(
                boundary(),
                boundary(
                    ideaModuleName = "app.test",
                    sourceSetName = "test",
                    sourceRoot = "/workspace/app/src/test/kotlin",
                    sourceKind = WorkspaceSourceRootKind.TEST,
                ),
                boundary(
                    ideaModuleName = "app.main.generated",
                    sourceRoot = "/workspace/app/build/generated/ksp/main/kotlin",
                    provenance = WorkspaceSourceRootProvenance.GENERATED,
                ),
            )
        return IntellijSearchScopeCompiler(
                SymbolDiscoveryConstraints(
                    directory =
                        SymbolDiscoveryDirectoryConstraint(
                            SymbolDiscoveryDirectory.parse(directory).refined(),
                            containment,
                        ),
                    packageName = null,
                ),
                observation = observation,
                directoryObserver = directoryObserver,
            )
            .compile(
                request(model)
                    .copy(
                        scope =
                            SymbolSearchScope.Workspace(
                                sourceKinds,
                                SymbolGeneratedSourcePolicy.EXCLUDE,
                                SymbolLibraryPolicy.EXCLUDE,
                            )
                    ),
                compiled(model),
                ALL_FILES,
                { IntellijVirtualFilePath.Unavailable },
                { IntellijLibraryMembership.NOT_LIBRARY },
            )
    }

    private fun request(model: WorkspaceSearchScopeModel): SymbolSearchScopeRequest =
        SymbolSearchScopeRequest(
            lease = SemanticReadLease(model.workspaceRoot, readTestGeneration(7).refined()),
            scope =
                SymbolSearchScope.GradleProject(
                    project = model.sourceRoots.first().project,
                    sourceKinds = SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                    generatedSources = SymbolGeneratedSourcePolicy.EXCLUDE,
                ),
        )

    private fun model(vararg boundaries: WorkspaceSourceRootBoundary): WorkspaceSearchScopeModel =
        when (
            val compilation =
                WorkspaceSearchScopeModel.compile(
                    workspaceRoot(),
                    ImportedWorkspaceModelState.COMPLETE,
                    boundaries.asList(),
                )
        ) {
            is WorkspaceSearchScopeModelCompilation.Compiled -> compilation.model
            is WorkspaceSearchScopeModelCompilation.Rejected -> error(compilation.failures)
        }

    private fun compiled(model: WorkspaceSearchScopeModel): WorkspaceSearchScopeModelCompilation =
        WorkspaceSearchScopeModelCompilation.Compiled(model)

    private fun boundary(
        ideaModuleName: String = "app.main",
        sourceSetName: String = "main",
        sourceRoot: String = "/workspace/app/src/main/kotlin",
        sourceKind: WorkspaceSourceRootKind = WorkspaceSourceRootKind.PRODUCTION,
        provenance: WorkspaceSourceRootProvenance = WorkspaceSourceRootProvenance.AUTHORED,
    ): WorkspaceSourceRootBoundary =
        WorkspaceSourceRootBoundary(
            ideaModuleName = ideaModuleName,
            linkedBuildRoot = Path.of("/workspace"),
            gradleProjectPath = ":app",
            sourceSetName = sourceSetName,
            sourceRoot = Path.of(sourceRoot),
            sourceKind = sourceKind,
            provenance = provenance,
        )

    private fun workspaceRoot(): CanonicalWorkspaceRoot =
        CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined()

    private class CountingObservation : IntellijReadObservation {
        private val counts = mutableMapOf<IntellijReadCounter, Int>()

        override fun count(counter: IntellijReadCounter, contributor: IntellijReadContributor, amount: Int) {
            counts[counter] = (counts[counter] ?: 0) + amount
        }

        override fun terminated(reason: IntellijReadTermination, contributor: IntellijReadContributor) = Unit

        fun scopeCounts(): Map<IntellijReadCounter, Int> = counts.filterKeys { it.name.startsWith("SCOPE_") }
    }

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }

    private companion object {
        val ALL_FILES =
            object : GlobalSearchScope() {
                override fun contains(file: VirtualFile): Boolean = true

                override fun isSearchInModuleContent(aModule: Module): Boolean = true

                override fun isSearchInLibraries(): Boolean = false
            }
    }
}

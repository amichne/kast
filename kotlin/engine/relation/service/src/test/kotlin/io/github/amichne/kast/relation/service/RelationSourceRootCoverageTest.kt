package io.github.amichne.kast.relation.service

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationCompilerPort
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.SemanticReadValidation
import io.github.amichne.kast.workspace.contract.SemanticReadValidationPort
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Each relation meaning needs every owned root among the sources that decide its rows to be imported. */
class RelationSourceRootCoverageTest {
    @Test
    fun `an unimported root in the search scope rejects each meaning before compiler work`() = runTest {
        val lease =
            SemanticReadLease(
                CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined(),
                readTestGeneration(19L).refined(),
            )
        val roots = unimportedRoots("core/src/main/java", "core/src/test/kotlin")
        val destination =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.TEST_ONLY,
                SymbolGeneratedSourcePolicy.EXCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )
        val asked = mutableListOf<SymbolSearchScope>()
        val service =
            RelationService(
                SemanticReadValidationPort { SemanticReadValidation.CURRENT },
                RelationCompilerPort { _, _ -> error("An uncovered scope must not reach the compiler") },
                { sources ->
                    asked += sources.scope
                    SourceRootCoverage.NotImported(roots)
                },
            )

        for (meaning in everyMeaning) {
            val request =
                RelationRequest.start(
                    relationSubject(lease),
                    meaning,
                    relationRequest(lease).budget,
                    RelationSearchBoundary.Explicit(destination),
                )
            assertEquals(RelationReadResult.SourceRootsNotImported(roots), service.read(request), "$meaning")
        }

        // The destination is asked about, never the subject's own wider scope. Callers and callees both read the
        // callback graph: a supplier of a lambda can be anywhere in the workspace, so they ask about all of it.
        val workspace =
            SymbolSearchScope.Workspace(
                SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
                SymbolGeneratedSourcePolicy.INCLUDE,
                SymbolLibraryPolicy.EXCLUDE,
            )
        assertEquals(
            everyMeaning.map {
                if (it == RelationMeaning.Callers || it == RelationMeaning.Callees) workspace else destination
            },
            asked,
        )
    }

    private val everyMeaning =
        listOf(
            RelationMeaning.References,
            RelationMeaning.TypeUses,
            RelationMeaning.Callers,
            RelationMeaning.Callees,
            RelationMeaning.Implementations,
            RelationMeaning.Inheritors,
            RelationMeaning.Overrides,
            RelationMeaning.Supers,
        )

    private fun unimportedRoots(vararg relative: String): UnimportedSourceRoots {
        val workspace = Path.of("/workspace")
        val model =
            (WorkspaceSearchScopeModel.compile(
                    CanonicalWorkspaceRoot.fromCanonicalPath(workspace).refined(),
                    ImportedWorkspaceModelState.COMPLETE,
                    relative.map {
                        WorkspaceSourceRootBoundary(
                            ideaModuleName = "core",
                            linkedBuildRoot = workspace,
                            gradleProjectPath = ":core",
                            sourceSetName = "main",
                            sourceRoot = workspace.resolve(it),
                            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                            provenance = WorkspaceSourceRootProvenance.AUTHORED,
                        )
                    },
                ) as WorkspaceSearchScopeModelCompilation.Compiled)
                .model
        return UnimportedSourceRoots.of(model, model.sourceRoots.first(), model.sourceRoots.drop(1))
    }

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }
}

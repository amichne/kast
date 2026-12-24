package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Test

class ExactDeclarationSelectorContractTest {
    @Test
    fun `selection can only retain a declaration stored by the exact batch`() {
        val candidate = candidate(offset = 7)
        val batch = batch(listOf(candidate))
        val selection = SymbolDiscoverySelection.select(batch, 0).refined()

        assertSame(candidate, selection.candidate)
        assertEquals(batch.lease, selection.lease)
        assertEquals(batch.scope, selection.scope)
        assertEquals(
            SymbolDiscoverySelectionFailure.NEGATIVE_ORDINAL,
            SymbolDiscoverySelection.select(batch, -1).rejected(),
        )
        assertEquals(
            SymbolDiscoverySelectionFailure.ORDINAL_OUT_OF_RANGE,
            SymbolDiscoverySelection.select(batch, 1).rejected(),
        )

        val fileBatch =
            batch(
                listOf(
                    SymbolDiscoveryCandidate.fromBoundary(
                            kind = SymbolDiscoveryKind.FILE,
                            rawName = "Service.kt",
                            lease = lease(),
                            nativePath = Path.of("/workspace/src/Service.kt"),
                            virtualFileUrl = "file:///workspace/src/Service.kt",
                            rawOffset = null,
                        )
                        .refined()
                ),
                kind = SymbolDiscoveryKind.FILE,
            )
        assertEquals(
            SymbolDiscoverySelectionFailure.FILE_IS_NOT_A_DECLARATION,
            SymbolDiscoverySelection.select(fileBatch, 0).rejected(),
        )
    }

    private fun candidate(offset: Int): SymbolDiscoveryCandidate =
        SymbolDiscoveryCandidate.fromBoundary(
                kind = SymbolDiscoveryKind.SYMBOL,
                rawName = "service",
                lease = lease(),
                nativePath = Path.of("/workspace/src/Service.kt"),
                virtualFileUrl = "file:///workspace/src/Service.kt",
                rawOffset = offset,
            )
            .refined()

    private fun batch(
        candidates: List<SymbolDiscoveryCandidate>,
        kind: SymbolDiscoveryKind = SymbolDiscoveryKind.SYMBOL,
        scope: SymbolSearchScope = workspaceScope(SymbolLibraryPolicy.EXCLUDE),
        constraints: SymbolDiscoveryConstraints = SymbolDiscoveryConstraints.None,
    ): SymbolDiscoveryBatch {
        val request = request(kind, candidates.size, scope, constraints)
        return SymbolDiscoveryBatch.create(
                request = request,
                candidates = candidates,
                encodedBytes =
                    SymbolDiscoveryByteCount.parse(candidates.sumOf { it.projectedUtf8Size().value }).refined(),
                examinedWorkUnits = SymbolDiscoveryWorkCount.parse(candidates.size.toLong()).refined(),
                timings =
                    SymbolDiscoveryTimings(
                        nativeQuery = SymbolDiscoveryElapsedNanoseconds.parse(1L).refined(),
                        projection = SymbolDiscoveryElapsedNanoseconds.parse(1L).refined(),
                    ),
            )
            .refined()
    }

    private fun request(
        kind: SymbolDiscoveryKind,
        resultLimit: Int,
        scope: SymbolSearchScope,
        constraints: SymbolDiscoveryConstraints,
    ): SymbolDiscoveryRequest =
        SymbolDiscoveryRequest(
            constraints = constraints,
            scope =
                SymbolSearchScopeRequest(
                    lease = lease(),
                    scope = scope,
                ),
            target =
                SymbolDiscoveryTarget.Name(
                    kind =
                        when (kind) {
                            SymbolDiscoveryKind.FILE -> SymbolNameDiscoveryKind.FILE
                            SymbolDiscoveryKind.CLASS -> SymbolNameDiscoveryKind.CLASS
                            SymbolDiscoveryKind.SYMBOL -> SymbolNameDiscoveryKind.SYMBOL
                            SymbolDiscoveryKind.TEXT -> error("text candidates are not declaration selectors")
                        },
                    pattern = SymbolDiscoveryPattern.parse("service").refined(),
                    match = SymbolDiscoveryMatch.FUZZY,
                    locals = SymbolLocalDeclarationPolicy.INCLUDE,
                ),
            budget =
                SymbolDiscoveryBudget(
                    resources =
                        ResourceBudget(
                            resultLimit = ResultLimit.parse(resultLimit.coerceAtLeast(1)).refined(),
                            workUnitLimit = WorkUnitLimit.parse(100L).refined(),
                            elapsedTimeLimit = ElapsedTimeLimitMillis.parse(1_000L).refined(),
                        ),
                    returnedBytes = SymbolDiscoveryByteLimit.parse(10_000L).refined(),
                ),
        )

    private fun workspaceScope(libraries: SymbolLibraryPolicy): SymbolSearchScope.Workspace =
        SymbolSearchScope.Workspace(
            sourceKinds = SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
            generatedSources = SymbolGeneratedSourcePolicy.INCLUDE,
            libraries = libraries,
        )

    private fun root(): CanonicalWorkspaceRoot =
        CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")).refined()

    private fun lease(): SemanticReadLease = SemanticReadLease(root(), readTestGeneration(19L).refined())

    private fun <Strong, Failure> Refinement<Strong, Failure>.refined(): Strong =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error(failure.toString())
        }

    private fun <Strong, Failure> Refinement<Strong, Failure>.rejected(): Failure =
        when (this) {
            is Refinement.Refined -> error(value.toString())
            is Refinement.Rejected -> failure
        }
}

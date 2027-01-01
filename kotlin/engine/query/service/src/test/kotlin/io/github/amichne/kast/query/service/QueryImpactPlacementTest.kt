package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryHostReadLimit
import io.github.amichne.kast.query.contract.QueryImpactPlacementFailure
import io.github.amichne.kast.query.contract.QueryImpactPlacementKey
import io.github.amichne.kast.query.contract.QueryImpactSitePlacement
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.query.contract.QueryWorkUsage
import io.github.amichne.kast.query.contract.placements
import io.github.amichne.kast.relation.contract.RelationWorkCount
import io.github.amichne.kast.relation.contract.ValueFlowCompilerPort
import io.github.amichne.kast.relation.contract.ValueFlowRequest
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSitePlacement
import io.github.amichne.kast.relation.contract.ValueSitePlacementFailure
import io.github.amichne.kast.relation.contract.ValueSitePlacementRead
import io.github.amichne.kast.relation.contract.ValueSitePlacementRequest
import io.github.amichne.kast.relation.contract.ValueSourceExcerpt
import io.github.amichne.kast.relation.contract.ValueSourcePosition
import io.github.amichne.kast.relation.contract.ValueTransferKind
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.ImportedSourceRoots
import io.github.amichne.kast.workspace.contract.ImportedWorkspaceModelState
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModel
import io.github.amichne.kast.workspace.contract.WorkspaceSearchScopeModelCompilation
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootBoundary
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootKind
import io.github.amichne.kast.workspace.contract.WorkspaceSourceRootProvenance
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/**
 * The Host covers each expansion domain before it reads one, and places each site of a finished investigation once,
 * under the authority that read it.
 */
class QueryImpactPlacementTest {
    @Test
    fun `a finished investigation keeps the Host position of each site its paths name`() = runTest {
        val f = QueryImpactExecutionFixture()
        val a = f.producer.site
        val b = f.site(30, ValueRole.LocalBinding)
        val script =
            f.script(
                listOf(
                    ImpactReadExpectation(a, listOf(f.edge(a, b, ValueTransferKind.LOCAL_BINDING))),
                    ImpactReadExpectation(b),
                )
            )
        val requests = mutableListOf<ValueSitePlacementRequest>()
        val port =
            object : ValueFlowCompilerPort {
                override suspend fun read(request: ValueFlowRequest, imported: ImportedSourceRoots) =
                    script.port.read(request, imported)

                override suspend fun place(request: ValueSitePlacementRequest): ValueSitePlacementRead {
                    requests += request
                    return placed(request)
                }
            }

        val rows = valuePaths(f.service(port).run(f.request()))

        assertEquals(listOf(listOf(a.range, b.range)), requests.map { it.ranges })
        assertEquals(
            QueryImpactSitePlacement.Placed(placement(a.range)),
            rows.placements.placement(QueryImpactPlacementKey.of(a)),
        )
        assertEquals(
            QueryImpactSitePlacement.Placed(placement(b.range)),
            rows.placements.placement(QueryImpactPlacementKey.of(b)),
        )
        script.assertConsumed()
    }

    @Test
    fun `the query charges each placement read to its work grant`() = runTest {
        val f = QueryImpactExecutionFixture()
        val a = f.producer.site
        val unplacedRun = f.service(f.script(listOf(ImpactReadExpectation(a))).port).run(f.request())
        val placing = f.script(listOf(ImpactReadExpectation(a)))
        val port =
            object : ValueFlowCompilerPort {
                override suspend fun read(request: ValueFlowRequest, imported: ImportedSourceRoots) =
                    placing.port.read(request, imported)

                override suspend fun place(request: ValueSitePlacementRequest) = placed(request)
            }

        val placedRun = f.service(port).run(f.request())

        assertEquals(work(unplacedRun) + PLACEMENT_WORK, work(placedRun))
    }

    @Test
    fun `a spent work grant withholds the placement read and says so for each site`() = runTest {
        val f = QueryImpactExecutionFixture()
        val a = f.producer.site
        val script = f.script(listOf(ImpactReadExpectation(a, work = 3)))
        val port =
            object : ValueFlowCompilerPort {
                override suspend fun read(request: ValueFlowRequest, imported: ImportedSourceRoots) =
                    script.port.read(request, imported)

                override suspend fun place(request: ValueSitePlacementRequest): ValueSitePlacementRead =
                    error("A spent grant must not read the Host document")
            }

        val rows = rows(f.service(port).run(f.request(work = 3)))

        assertEquals(
            QueryImpactSitePlacement.Unplaced(
                QueryImpactPlacementFailure.Withheld(QueryHostReadLimit.WORK_LIMIT_REACHED)
            ),
            rows.placements.placement(QueryImpactPlacementKey.of(a)),
        )
        script.assertConsumed()
    }

    @Test
    fun `a port that reads no document leaves each site unplaced with its cause`() = runTest {
        val f = QueryImpactExecutionFixture()
        val a = f.producer.site
        val script = f.script(listOf(ImpactReadExpectation(a)))

        val rows = valuePaths(f.service(script.port).run(f.request()))

        assertEquals(
            QueryImpactSitePlacement.Unplaced(
                QueryImpactPlacementFailure.Host(ValueSitePlacementFailure.PORT_UNCONFIGURED)
            ),
            rows.placements.placement(QueryImpactPlacementKey.of(a)),
        )
    }

    @Test
    fun `an unimported root in the expansion domain rejects before any value flow is read`() = runTest {
        val f = QueryImpactExecutionFixture()
        val roots = unimportedRoot()
        val port =
            object : ValueFlowCompilerPort {
                override suspend fun read(request: ValueFlowRequest, imported: ImportedSourceRoots) =
                    error("An uncovered domain must not be read")

                override suspend fun place(request: ValueSitePlacementRequest) =
                    error("An uncovered domain has no site to place")
            }

        assertEquals(
            QueryExecutionResult.SourceRootsNotImported(roots),
            f.service(port, sourceRoots = { SourceRootCoverage.NotImported(roots) }).run(f.request()),
        )
    }

    private fun unimportedRoot(): UnimportedSourceRoots {
        val workspace = Path.of("/workspace")
        val model =
            (WorkspaceSearchScopeModel.compile(
                    CanonicalWorkspaceRoot.fromCanonicalPath(workspace).refined(),
                    ImportedWorkspaceModelState.COMPLETE,
                    listOf(
                        WorkspaceSourceRootBoundary(
                            ideaModuleName = "core.main",
                            linkedBuildRoot = workspace,
                            gradleProjectPath = ":core",
                            sourceSetName = "main",
                            sourceRoot = workspace.resolve("core/src/main/java"),
                            sourceKind = WorkspaceSourceRootKind.PRODUCTION,
                            provenance = WorkspaceSourceRootProvenance.AUTHORED,
                        )
                    ),
                ) as WorkspaceSearchScopeModelCompilation.Compiled)
                .model
        return UnimportedSourceRoots.of(model, model.sourceRoots.single(), emptyList())
    }

    private fun valuePaths(result: QueryExecutionResult): QueryRows.ValuePaths =
        assertInstanceOf(QueryExecutionResult.Complete::class.java, result).result.rows as QueryRows.ValuePaths

    /** The value paths of a complete or a partial run. */
    private fun rows(result: QueryExecutionResult): QueryRows.ValuePaths =
        when (result) {
            is QueryExecutionResult.Complete -> result.result.rows as QueryRows.ValuePaths
            is QueryExecutionResult.Qualified -> result.result.rows as QueryRows.ValuePaths
            else -> error("Expected value paths: $result")
        }

    private fun work(result: QueryExecutionResult): Long =
        assertInstanceOf(QueryWorkUsage.Observed::class.java, result.workUsage).count.value

    /** Each requested range at its recognisable position, with the work of one file and each range. */
    private fun placed(request: ValueSitePlacementRequest): ValueSitePlacementRead =
        ValueSitePlacementRead.Placed.of(
            request,
            request.ranges.associateWith(::placement),
            RelationWorkCount.parse(PLACEMENT_WORK).refined(),
        )

    private fun placement(range: ExactDeclarationTextRange) =
        ValueSitePlacement(
            position(range.startInclusive),
            position(range.endExclusive),
            ValueSourceExcerpt.of("x".repeat(range.endExclusive), range).refined(),
        )

    /** A distinct, recognisable line and column for each offset. */
    private fun position(offset: Int): ValueSourcePosition =
        ValueSourcePosition.of(offset / 10 + 1, offset % 10 + 1).refined()

    private fun <V, F> Refinement<V, F>.refined(): V =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Fixture value rejected: $failure")
        }

    private companion object {
        const val PLACEMENT_WORK = 7L
    }
}

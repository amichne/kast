package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryImpactPlacementFailure
import io.github.amichne.kast.query.contract.QueryImpactSitePlacement
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.query.contract.placements
import io.github.amichne.kast.relation.contract.ValueFlowCompilerPort
import io.github.amichne.kast.relation.contract.ValueFlowRequest
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSitePlacement
import io.github.amichne.kast.relation.contract.ValueSitePlacementFailure
import io.github.amichne.kast.relation.contract.ValueSitePlacementRead
import io.github.amichne.kast.relation.contract.ValueSitePlacementRequest
import io.github.amichne.kast.relation.contract.ValueSourcePosition
import io.github.amichne.kast.relation.contract.ValueTransferKind
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** The Host places each site of a finished investigation once, under the authority that read it. */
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
                override suspend fun read(request: ValueFlowRequest) = script.port.read(request)

                override suspend fun place(request: ValueSitePlacementRequest): ValueSitePlacementRead {
                    requests += request
                    return ValueSitePlacementRead.Placed.of(
                        request,
                        request.ranges.associateWith {
                            ValueSitePlacement(position(it.startInclusive), position(it.endExclusive))
                        },
                    )
                }
            }

        val rows = valuePaths(f.service(port).run(f.request()))

        assertEquals(listOf(listOf(a.range, b.range)), requests.map { it.ranges })
        assertEquals(
            QueryImpactSitePlacement.Placed(
                ValueSitePlacement(position(a.range.startInclusive), position(a.range.endExclusive))
            ),
            rows.placements.placement(a),
        )
        assertEquals(
            QueryImpactSitePlacement.Placed(
                ValueSitePlacement(position(b.range.startInclusive), position(b.range.endExclusive))
            ),
            rows.placements.placement(b),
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
            rows.placements.placement(a),
        )
    }

    private fun valuePaths(result: QueryExecutionResult): QueryRows.ValuePaths =
        assertInstanceOf(QueryExecutionResult.Complete::class.java, result).result.rows as QueryRows.ValuePaths

    /** A distinct, recognisable line and column for each offset. */
    private fun position(offset: Int): ValueSourcePosition =
        when (val position = ValueSourcePosition.of(offset / 10 + 1, offset % 10 + 1)) {
            is Refinement.Refined -> position.value
            is Refinement.Rejected -> error("Fixture position rejected: ${position.failure}")
        }
}

package io.github.amichne.kast.query.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryLimitation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.traversal.contract.TraversalLimitation
import io.github.amichne.kast.traversal.contract.TraversalResult
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class QueryWalkOmissionTest {
    @Test
    fun `a walk that ends on a relation limitation keeps each reason as an omission`() = runTest {
        QueryServiceTest().apply {
            val selected = selector(selection())
            val service =
                walkService(
                    traversal = { plan ->
                        TraversalResult.qualifiedTerminal(
                                page(plan, listOf(walkRecord(plan, 100)), 1),
                                setOf(TraversalLimitation.ONE_HOP_INCOMPLETE),
                                setOf(RelationLimitation.UNSUPPORTED_ITEM, RelationLimitation.UNRESOLVED_TARGET),
                            )
                            .refined()
                    }
                )
            val qualified =
                assertInstanceOf(
                    QueryExecutionResult.Qualified::class.java,
                    service.run(request(walkPlan(selected), 20, resultLimit = 10)),
                )
            assertEquals(
                listOf(RelationLimitation.UNRESOLVED_TARGET, RelationLimitation.UNSUPPORTED_ITEM),
                qualified.result.omissions.map { it.evidence.reason },
            )
            assertEquals(setOf(selected), qualified.result.omissions.map { it.subject }.toSet())
            assertEquals(setOf(RelationMeaning.Callers), qualified.result.omissions.map { it.meaning }.toSet())
            assertTrue(QueryLimitation.TRAVERSAL_INCOMPLETE in qualified.coverage.limitations)
        }
    }

    @Test
    fun `a walk that ends on its own bound records no relation omission`() = runTest {
        QueryServiceTest().apply {
            val selected = selector(selection())
            val service =
                walkService(
                    traversal = { plan ->
                        TraversalResult.qualifiedTerminal(
                                page(plan, listOf(walkRecord(plan, 100)), 1),
                                setOf(TraversalLimitation.DEPTH_LIMIT_REACHED),
                                emptySet(),
                            )
                            .refined()
                    }
                )
            val qualified =
                assertInstanceOf(
                    QueryExecutionResult.Qualified::class.java,
                    service.run(request(walkPlan(selected), 20, resultLimit = 10)),
                )
            assertEquals(emptyList<RelationLimitation>(), qualified.result.omissions.map { it.evidence.reason })
        }
    }
}

private fun <Value, Failure> Refinement<Value, Failure>.refined(): Value = (this as Refinement.Refined).value

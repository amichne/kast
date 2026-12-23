package io.github.amichne.kast.traversal.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.traversal.contract.TraversalDispatch
import io.github.amichne.kast.traversal.contract.TraversalPlan
import io.github.amichne.kast.traversal.contract.TraversalPlanFailure
import io.github.amichne.kast.traversal.contract.TraversalQualification
import io.github.amichne.kast.traversal.contract.TraversalRecord
import io.github.amichne.kast.traversal.contract.TraversalResult
import kotlin.coroutines.Continuation
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.coroutines.startCoroutine
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/**
 * `client` is called only by `impl`. `impl` overrides `iface`, and `controller` calls through `iface`. A declared
 * CALLERS walk stops at `impl`; a walk through supers reaches `controller` with an explicit supers hop.
 */
class TraversalDispatchTest {
    private val fixture = TraversalTestFixture()
    private val client = fixture.selector("client", 10)
    private val impl = fixture.selector("impl", 20)
    private val iface = fixture.selector("iface", 30)
    private val controller = fixture.selector("controller", 40)
    private val reads = mutableListOf<Pair<String, RelationMeaning>>()

    private val graph: Map<Pair<SymbolSelector, RelationMeaning>, List<SymbolSelector>> =
        mapOf(
            (client to RelationMeaning.Callers) to listOf(impl),
            (impl to RelationMeaning.Supers) to listOf(iface),
            (iface to RelationMeaning.Callers) to listOf(controller),
        )

    private val reader = OneHopRelationReader { request ->
        reads += request.node.fingerprint.value to request.meaning
        val subject =
            listOf(client, impl, iface, controller).single {
                it.fingerprint.value == request.node.fingerprint.value
            }
        fixture.completeRead(request, graph[subject to request.meaning].orEmpty())
    }

    @Test
    fun `a declared callers walk stops at the implementation`() {
        val result = complete(plan(TraversalDispatch.DECLARED))
        assertEquals(listOf("impl" to RelationMeaning.Callers), result.page.records.map(::edge))
        assertEquals(setOf(RelationMeaning.Callers), reads.map { it.second }.toSet())
    }

    @Test
    fun `a callers walk through supers crosses the interface with an explicit supers hop`() {
        val result = complete(plan(TraversalDispatch.THROUGH_SUPERS))
        assertEquals(
            listOf(
                "impl" to RelationMeaning.Callers,
                "iface" to RelationMeaning.Supers,
                "controller" to RelationMeaning.Callers,
            ),
            result.page.records.map(::edge),
        )
        assertEquals(listOf(1, 2, 3), result.page.records.map { it.depth.value })
        // Each node is read once for each meaning, and never twice.
        assertEquals(reads.distinct(), reads)
        assertEquals(8, reads.size)
    }

    @Test
    fun `the supers hop counts toward the requested depth`() {
        val result = complete(plan(TraversalDispatch.THROUGH_SUPERS, depth = 2))
        assertEquals(
            listOf("impl" to RelationMeaning.Callers, "iface" to RelationMeaning.Supers),
            result.page.records.map(::edge),
        )
    }

    @Test
    fun `a resumed walk through supers keeps its dispatch and finds the same edges`() {
        var plan = plan(TraversalDispatch.THROUGH_SUPERS, records = 1)
        val records = mutableListOf<TraversalRecord>()
        repeat(10) {
            when (val result = TraversalService(reader).runBlocking(plan)) {
                is TraversalResult.Complete -> {
                    records += result.page.records
                    assertEquals(
                        listOf("impl", "iface", "controller"),
                        records.map { record -> edge(record).first },
                    )
                    return
                }
                is TraversalResult.Qualified -> {
                    records += result.page.records
                    val resume = assertInstanceOf(TraversalQualification.Resumable::class.java, result.qualification)
                    assertEquals(TraversalDispatch.THROUGH_SUPERS, resume.continuation.dispatch)
                    plan =
                        TraversalPlan.resume(client, RelationMeaning.Callers, plan.budget, resume.continuation)
                            .refined()
                }
                is TraversalResult.Rejected -> error("unexpected rejection: ${result.reason}")
                is TraversalResult.SourceRootsNotImported -> error("Unexpected unimported source roots")
            }
        }
        error("the walk did not complete")
    }

    @Test
    fun `dispatch is part of the walk identity`() {
        assertNotEquals(plan(TraversalDispatch.DECLARED).identity, plan(TraversalDispatch.THROUGH_SUPERS).identity)
    }

    @Test
    fun `only a callers walk can follow supers`() {
        val failure =
            TraversalPlan.start(
                client,
                RelationMeaning.Callees,
                fixture.plan(client).budget,
                dispatch = TraversalDispatch.THROUGH_SUPERS,
            )
        assertEquals(
            TraversalPlanFailure.DISPATCH_REQUIRES_CALLERS,
            assertInstanceOf(Refinement.Rejected::class.java, failure).failure,
        )
    }

    private fun plan(dispatch: TraversalDispatch, depth: Int = 4, records: Int = 50): TraversalPlan =
        TraversalPlan.start(
                client,
                RelationMeaning.Callers,
                fixture
                    .plan(
                        client,
                        depth = depth,
                        aggregateRecords = records,
                        oneHop = fixture.relationBudget(records = records),
                    )
                    .budget,
                dispatch = dispatch,
            )
            .refined()

    private fun complete(plan: TraversalPlan): TraversalResult.Complete =
        assertInstanceOf(TraversalResult.Complete::class.java, TraversalService(reader).runBlocking(plan))

    private fun edge(record: TraversalRecord): Pair<String, RelationMeaning> =
        record.related.name.value to record.fact.meaning

    private fun TraversalService.runBlocking(plan: TraversalPlan): TraversalResult {
        var outcome: Result<TraversalResult>? = null
        suspend { run(plan) }
            .startCoroutine(
                object : Continuation<TraversalResult> {
                    override val context = EmptyCoroutineContext

                    override fun resumeWith(result: Result<TraversalResult>) {
                        outcome = result
                    }
                }
            )
        return checkNotNull(outcome).getOrThrow()
    }
}

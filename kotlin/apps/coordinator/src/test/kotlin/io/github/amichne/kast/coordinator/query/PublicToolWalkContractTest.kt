package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolCount
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QueryWalkDispatchDocument
import io.github.amichne.kast.protocol.contract.TraversalStrategyDocument
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class PublicToolWalkContractTest {
    @Test
    fun `omitted depth requests exhaustive workspace traversal`() {
        val reference = (ProtocolText.parse("NON_ISSUED_SCHEMA_TEST_ONLY") as Refinement.Refined).value
        val source =
            PublicToolReferenceSource((BoundedProtocolList.create(listOf(reference)) as Refinement.Refined).value)
        val steps =
            (BoundedProtocolList.create(listOf<PublicToolStep>(PublicToolWalk(PublicToolRelation.CALLEES)))
                    as Refinement.Refined)
                .value
        val encoded =
            Json.encodeToJsonElement(
                PublicToolQuerySymbols.serializer(),
                PublicToolQuerySymbols(PublicToolRunAction(source, steps, PublicToolEmit())),
            )
        val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, encoded) as Refinement.Refined
        val run = (admitted.value.canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
        val walk = Json.encodeToJsonElement(QueryStepDocument.serializer(), run.steps.values.single()).jsonObject
        assertEquals("EXHAUSTIVE", walk["extent"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
        assertEquals(
            io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument.Workspace,
            (run.steps.values.single() as QueryStepDocument.Walk).expansionScope,
        )
    }

    @Test
    fun `omitted nullable and explicit controls lower to the same effective query`() {
        val reference = (ProtocolText.parse("NON_ISSUED_SCHEMA_TEST_ONLY") as Refinement.Refined).value
        val source =
            PublicToolReferenceSource((BoundedProtocolList.create(listOf(reference)) as Refinement.Refined).value)
        val depth = (ProtocolCount.parse(1) as Refinement.Refined).value
        val step = PublicToolWalk(PublicToolRelation.CALLERS, depth, PublicToolBoundedFanOutStrategy(32))
        val steps = (BoundedProtocolList.create(listOf<PublicToolStep>(step)) as Refinement.Refined).value
        val input = PublicToolQuerySymbols(PublicToolRunAction(source, steps, PublicToolEmit()))
        val omitted = Json {
            explicitNulls = false
            encodeDefaults = false
        }
        val explicit = Json {
            explicitNulls = true
            encodeDefaults = true
        }
        val requests =
            listOf(omitted, explicit).map { codec ->
                val document = codec.encodeToJsonElement(PublicToolQuerySymbols.serializer(), input)
                val admitted =
                    PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, document) as Refinement.Refined
                (admitted.value.canonical as PublicToolCanonical.Query).request
            }
        assertEquals(requests.first(), requests.last())
        val walk = ((requests.first() as QueryRunRequest.Run).steps.values.single() as QueryStepDocument.Walk)
        assertEquals(io.github.amichne.kast.protocol.contract.TraversalExtentDocument.ThroughDepth(depth), walk.extent)
        assertEquals(
            TraversalStrategyDocument.BoundedFanOut((ProtocolCount.parse(32) as Refinement.Refined).value),
            walk.strategy,
        )
    }

    @Test
    fun `walk depth and strategy lower without losing typed traversal output`() {
        val reference = (ProtocolText.parse("NON_ISSUED_SCHEMA_TEST_ONLY") as Refinement.Refined).value
        val source =
            PublicToolReferenceSource((BoundedProtocolList.create(listOf(reference)) as Refinement.Refined).value)
        val depth = (ProtocolCount.parse(3) as Refinement.Refined).value
        val fanOut = PublicToolBoundedFanOutStrategy(2)
        for ((provided, expected) in
            listOf(
                null to TraversalStrategyDocument.BreadthFirst,
                fanOut to TraversalStrategyDocument.BoundedFanOut((ProtocolCount.parse(2) as Refinement.Refined).value),
            )) {
            val steps =
                (BoundedProtocolList.create(
                        listOf<PublicToolStep>(PublicToolWalk(PublicToolRelation.CALLERS, depth, provided))
                    ) as Refinement.Refined)
                    .value
            val input =
                PublicToolQuerySymbols(
                    PublicToolRunAction(source, steps, PublicToolEmit(PublicToolTraversalRecordsOutput))
                )
            val encoded = Json.encodeToJsonElement(PublicToolQuerySymbols.serializer(), input)
            val request = encoded.jsonObject.getValue("request").jsonObject
            val walk = request.getValue("steps").jsonArray.single().jsonObject
            assertEquals("WALK", walk.getValue("type").jsonPrimitive.content)
            assertEquals(3, walk.getValue("maximum_depth").jsonPrimitive.int)
            val output = request.getValue("terminal_step").jsonObject.getValue("output").jsonObject
            assertEquals("TRAVERSAL_RECORDS", output.getValue("type").jsonPrimitive.content)
            if (provided == fanOut) {
                val strategy = walk.getValue("strategy").jsonObject
                assertEquals("BOUNDED_FAN_OUT", strategy.getValue("type").jsonPrimitive.content)
                assertEquals(2, strategy.getValue("maximum_edges_per_node").jsonPrimitive.int)
            }
            val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, encoded) as Refinement.Refined
            val run = (admitted.value.canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
            val lowered = run.steps.values.single() as QueryStepDocument.Walk
            assertEquals(
                io.github.amichne.kast.protocol.contract.TraversalExtentDocument.ThroughDepth(depth),
                lowered.extent,
            )
            assertEquals(expected, lowered.strategy)
            assertEquals(QueryOutputDocument.TraversalRecords, run.output)
        }
    }

    @Test
    fun `walk dispatch lowers omitted and declared alike and keeps through supers`() {
        val reference = (ProtocolText.parse("NON_ISSUED_SCHEMA_TEST_ONLY") as Refinement.Refined).value
        val source =
            PublicToolReferenceSource((BoundedProtocolList.create(listOf(reference)) as Refinement.Refined).value)
        for ((provided, expected) in
            listOf(
                null to QueryWalkDispatchDocument.DECLARED,
                PublicToolWalkDispatch.DECLARED to QueryWalkDispatchDocument.DECLARED,
                PublicToolWalkDispatch.THROUGH_SUPERS to QueryWalkDispatchDocument.THROUGH_SUPERS,
            )) {
            val step = PublicToolWalk(PublicToolRelation.CALLERS, dispatch = provided)
            val steps = (BoundedProtocolList.create(listOf<PublicToolStep>(step)) as Refinement.Refined).value
            val encoded =
                Json.encodeToJsonElement(
                    PublicToolQuerySymbols.serializer(),
                    PublicToolQuerySymbols(PublicToolRunAction(source, steps, PublicToolEmit())),
                )
            val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, encoded) as Refinement.Refined
            val run = (admitted.value.canonical as PublicToolCanonical.Query).request as QueryRunRequest.Run
            assertEquals(expected, (run.steps.values.single() as QueryStepDocument.Walk).dispatch)
        }
    }
}

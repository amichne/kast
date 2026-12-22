package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackNavigationDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.originalEvidenceSummaryDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.budget
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.policy
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * The declaration that holds the lambda does not supply it: a call omits the argument, or a factory returns the lambda.
 * A callers query answers completely with no row for the lambda, and its navigation names the gap.
 */
internal class NativeForeignLambdaSupplierCallersTest : NativeDeclaredEffectSetFixtureTest() {
    fun testAnOmittedArgumentAnswersTheCallersQuery() = assertAnswered(OMITTED_ARGUMENT)

    fun testAnOmittedArgumentOfAnInlineFunctionAnswersTheCallersQuery() =
        assertAnswered(
            "inline fun wrapper(block: () -> Int = { proof.target() }): Int = block()\n" +
                "fun entry(): Int = wrapper()\n"
        )

    fun testAReturnedLambdaAnswersTheCallersQuery() =
        assertAnswered(
            "import proof.target\nfun wrapper(block: () -> Int): Int = block()\n" +
                "fun make(): () -> Int = { target() }\n" +
                "fun entry(): Int = wrapper(make())\n"
        )

    fun testAnOmittedArgumentAnswersTheCallersWalk(): Unit = runBlocking {
        val run = request()
        val related = run.steps.values.single() as QueryStepDocument.Related
        val walk = QueryStepDocument.Walk(RelationKindDocument.CALLERS, expansionScope = related.expansionScope)
        val result =
            complete(
                OMITTED_ARGUMENT,
                run.copy(steps = BoundedProtocolList.create(listOf<QueryStepDocument>(walk)).traceRefined()),
            )
        assertUnsupportedSupply(
            result.walkObservations.values.flatMap { it.callbackObservations.values }.single().observation.navigation
        )
    }

    /** The control: a call that supplies its own argument leaves the default value without a use. */
    fun testAnUnusedDefaultKeepsItsProvenNavigation(): Unit = runBlocking {
        val navigation =
            navigation(
                "fun wrapper(block: () -> Int = { proof.target() }): Int = block()\n" +
                    "fun entry(): Int = wrapper { 2 }\n"
            )
        assertTrue("Expected Proven, received $navigation", navigation is QueryCallbackNavigationDocument.Proven)
    }

    private fun assertAnswered(source: String): Unit = runBlocking { assertUnsupportedSupply(navigation(source)) }

    private fun assertUnsupportedSupply(navigation: QueryCallbackNavigationDocument) =
        assertEquals(
            QueryCallbackGraphCauseDocument.Unavailable(QueryCallbackFlowCauseDocument.UNSUPPORTED_CALLBACK_SUPPLY),
            (navigation as QueryCallbackNavigationDocument.Unproven).cause,
        )

    private suspend fun navigation(source: String): QueryCallbackNavigationDocument {
        val result = complete(source, request())
        assertEquals(1, result.originalEvidenceSummaryDocument?.excludedCallbackCalls?.value)
        return result.relationObservations.values.flatMap { it.callbackObservations.values }.single().navigation
    }

    /** A complete answer that names no caller: no caller row credits a lambda that another declaration supplies. */
    private suspend fun complete(source: String, query: QueryRunRequest): QueryRunResult {
        val fixture =
            prepare(
                listOf(
                    "Targets.kt" to "package proof\nfun target() = 1\n",
                    "Suppliers.kt" to "package consumer\n$source",
                ),
                "stdlib-run-catching.json",
            )
        val outcome =
            fixture.protocol().execute(request = query, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        val result = (outcome as OperationOutcome.Complete).evidence.payload
        assertEquals(emptyList<QueryResultItemDocument>(), result.items.values)
        return result
    }

    private companion object {
        const val OMITTED_ARGUMENT =
            "fun wrapper(block: () -> Int = { proof.target() }): Int = block()\n" + "fun entry(): Int = wrapper()\n"
    }
}

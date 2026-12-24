package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.QueryCallableTargetDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBodyDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackForwardingEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackSupplierInventoryDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryImmutableCallbackValueOriginDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.query.protocol.CanonicalQueryProtocol
import io.github.amichne.kast.query.protocol.QueryPublishedPage
import kotlinx.coroutines.runBlocking

/** Real module dependencies and canonical queries expose traversal scope loss in callback proof. */
class NativeCrossModuleCallbackTest : NativeSmartModeFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    fun testDirectCallerControl() = runBlocking {
        val result =
            related(
                supply = CrossModuleCallbackSupply.DIRECT,
                root = CrossModuleCallbackUnit.SIGNAL,
                name = "pulse",
                relation = RelationKindDocument.CALLERS,
                destination = CrossModuleCallbackRequests.domain(CrossModuleCallbackUnit.CLIENT),
            )
        val callers =
            result.items.values.map { identity(checkNotNull((it as QueryResultItemDocument.ExactSymbol).signature)) }
        assertEquals(listOf("client.direct"), callers)
    }

    fun testScopedCallersKeepTheOutsideReceiverAndForwarding() = runBlocking {
        val result =
            related(
                supply = CrossModuleCallbackSupply.ANONYMOUS,
                root = CrossModuleCallbackUnit.SIGNAL,
                name = "pulse",
                relation = RelationKindDocument.CALLERS,
                destination = CrossModuleCallbackRequests.domain(CrossModuleCallbackUnit.CLIENT),
            )
        assertInPlaceCaller(result)
        assertAnonymousCallback(result)
    }

    fun testWorkspaceCallersControl() = runBlocking {
        val result =
            related(
                supply = CrossModuleCallbackSupply.ANONYMOUS,
                root = CrossModuleCallbackUnit.SIGNAL,
                name = "pulse",
                relation = RelationKindDocument.CALLERS,
                destination = QueryExpansionScopeDocument.Workspace,
            )
        assertInPlaceCaller(result)
        assertAnonymousCallback(result)
    }

    /** `relay.deliver` runs the lambda of `client.supply`, and no callee row names `signal.pulse`. */
    fun testScopedCalleesKeepTheOutsideCallbackOwner() = runBlocking {
        val result =
            unprovenRelated(
                supply = CrossModuleCallbackSupply.ANONYMOUS,
                root = CrossModuleCallbackUnit.CLIENT,
                name = "supply",
                relation = RelationKindDocument.CALLEES,
                destination = CrossModuleCallbackRequests.domain(CrossModuleCallbackUnit.SIGNAL),
            )
        assertTrue("A non-inline callback must not fabricate a named-call edge", result.items.values.isEmpty())
        assertAnonymousCallback(result)
    }

    fun testScopedParameterInvocationKeepsOutsideSuppliers() = runBlocking {
        val result =
            related(
                supply = CrossModuleCallbackSupply.NAMED,
                root = CrossModuleCallbackUnit.RELAY,
                name = "deliver",
                relation = RelationKindDocument.CALLEES,
                destination = CrossModuleCallbackRequests.domain(CrossModuleCallbackUnit.SIGNAL),
            )
        val invocation =
            result.relationObservations.values
                .flatMap { it.callableObservations.values }
                .map { it.target }
                .filterIsInstance<QueryCallableTargetDocument.ParameterInvocation>()
                .single()
        assertEquals("relay.deliver", identity(invocation.parameter.callable.compilerTarget.compilerEvidence.signature))
        val inventory = invocation.suppliers as QueryCallbackSupplierInventoryDocument.Exhaustive
        val supplier = inventory.partitions.values.flatMap { it.suppliers.values }.single()
        val origin = supplier.value.origin as QueryImmutableCallbackValueOriginDocument.Named
        assertEquals("signal.pulse", identity(origin.target.compilerTarget.compilerEvidence.signature))
    }

    fun testScopedCallersKeepAnInsideInvocationWithOutsideSupply() = runBlocking {
        val result =
            related(
                supply = CrossModuleCallbackSupply.ANONYMOUS,
                root = CrossModuleCallbackUnit.SIGNAL,
                name = "pulse",
                relation = RelationKindDocument.CALLERS,
                destination = CrossModuleCallbackRequests.domain(CrossModuleCallbackUnit.RELAY),
            )
        // The lexical owner `client.supply` is outside the RELAY destination, so no caller row may name it.
        assertTrue("A caller row must stay inside the destination", result.items.values.isEmpty())
        assertAnonymousCallback(result)
    }

    /** `relay.forward` runs the lambda through `relay.deliver` before it returns, so the lexical owner is a caller. */
    private fun assertInPlaceCaller(result: QueryRunResult) {
        val row = result.items.values.single() as QueryResultItemDocument.ExactSymbol
        assertEquals("client.supply", identity(checkNotNull(row.signature)))
        assertEquals(
            RelationCallerAttributionDocument.CallbackInPlace(CallbackInPlaceProofDocument.CompilerScan),
            row.connections.values.single().attribution,
        )
    }

    private fun assertAnonymousCallback(result: QueryRunResult) {
        val callbacks = result.relationObservations.values.flatMap { it.callbackObservations.values }
        assertEquals("The query must preserve the callback path", 1, callbacks.size)
        val callback = callbacks.single()
        assertEquals("client.supply", identity(callback.lexicalOwner.compilerTarget.compilerEvidence.signature))
        assertEquals("signal.pulse", identity(callback.target.compilerTarget.compilerEvidence.signature))
        val flow = callback.flow as QueryCallbackFlowDocument.Observed
        val binding = flow.binding as QueryCallbackBindingDocument.Bound
        assertEquals("relay.forward", identity(binding.callable.compilerTarget.compilerEvidence.signature))
        assertEquals(0, binding.position.value)
        assertEquals(QueryCallbackInvocationScanDocument.EXHAUSTIVE, flow.scan)
        assertTrue(flow.obligations.values.isEmpty())
        assertEquals(1, flow.invocations.values.size)
        val owner = flow.invocations.values.single().owner as QueryCallbackBodyDocument.Named
        assertEquals("relay.deliver", identity(owner.callable.compilerTarget.compilerEvidence.signature))
        val forwarding = flow.forwarding as QueryCallbackForwardingEvidenceDocument.ExhaustedGraph
        val edge = forwarding.forwardings.values.single()
        assertEquals("relay.forward", identity(edge.source.callable.compilerTarget.compilerEvidence.signature))
        assertEquals("relay.deliver", identity(edge.target.callable.compilerTarget.compilerEvidence.signature))
        assertEquals(0, edge.source.position.value)
        assertEquals(0, edge.target.position.value)
        val invocationStart =
            CrossModuleCallbackUnit.RELAY.source(CrossModuleCallbackSupply.ANONYMOUS).indexOf("action()")
        assertEquals(invocationStart, flow.invocations.values.single().occurrence.range.startInclusive.value)
        assertEquals(
            invocationStart + "action()".length,
            flow.invocations.values.single().occurrence.range.endExclusive.value,
        )
    }

    private suspend fun related(
        supply: CrossModuleCallbackSupply,
        root: CrossModuleCallbackUnit,
        name: String,
        relation: RelationKindDocument,
        destination: QueryExpansionScopeDocument,
    ): QueryRunResult {
        val outcome = prepared(supply).outcome(root = root, name = name, relation = relation, destination = destination)
        assertTrue(
            "Expected complete $relation with outside callback evidence: $outcome",
            outcome is OperationOutcome.Complete,
        )
        return (outcome as OperationOutcome.Complete).evidence.payload
    }

    /** The answer is not complete for the call in the lambda. The retained evidence still holds the callback path. */
    private suspend fun unprovenRelated(
        supply: CrossModuleCallbackSupply,
        root: CrossModuleCallbackUnit,
        name: String,
        relation: RelationKindDocument,
        destination: QueryExpansionScopeDocument,
    ): QueryRunResult {
        val read = prepared(supply)
        val outcome = read.outcome(root = root, name = name, relation = relation, destination = destination)
        assertTrue("Expected an unproven $relation: $outcome", outcome is OperationOutcome.Rejected)
        val completion = (outcome as OperationOutcome.Rejected).reason as QueryRunRejection.CompletionUnproven
        assertEquals(QueryCompletionUnprovenReason.CALLBACK_GRAPH_UNPROVEN, completion.reason)
        assertEquals(
            QueryCallbackGraphCauseDocument.Unavailable(QueryCallbackFlowCauseDocument.UNSUPPORTED_CALLBACK_SUPPLY),
            completion.callbackGraphFailure?.cause,
        )
        val retained = read.run((completion.evidence as QueryCompletionEvidenceDocument.Retained).readRequest())
        assertTrue("The rejected answer must keep its evidence: $retained", retained is OperationOutcome.Qualified)
        return (retained as OperationOutcome.Qualified).evidence.payload
    }

    private fun prepared(supply: CrossModuleCallbackSupply): CrossModuleRead {
        val fixture =
            NativeCrossModuleCallbackFixture(project, getOrCreateProjectBaseDir(), module)
                .prepare(supply, ::registerTestProjectJdk)
        return CrossModuleRead(supply, fixture, fixture.protocol())
    }

    private class CrossModuleRead(
        private val supply: CrossModuleCallbackSupply,
        private val fixture: NativeScopedTraceFixture,
        private val protocol: CanonicalQueryProtocol,
    ) {
        suspend fun run(request: QueryRunRequest): QueryPublishedPage =
            protocol.execute(
                request = request,
                lease = fixture.lease,
                budget = CrossModuleCallbackRequests.budget,
                policy = CrossModuleCallbackRequests.policy,
            )

        suspend fun outcome(
            root: CrossModuleCallbackUnit,
            name: String,
            relation: RelationKindDocument,
            destination: QueryExpansionScopeDocument,
        ): QueryPublishedPage {
            val discovered = run(CrossModuleCallbackRequests.discover(root, name, supply))
            assertTrue(
                "The real module fixture must resolve its exact root: $discovered",
                discovered is OperationOutcome.Complete,
            )
            val selected =
                (discovered as OperationOutcome.Complete).evidence.payload.items.values.single()
                    as QueryResultItemDocument.ExactSymbol
            val outcome = run(CrossModuleCallbackRequests.related(selected.ref, relation, destination))
            println("Cross-module $relation terminations=${fixture.observation.terminations}")
            println("Cross-module discovery and relation counters=${fixture.observation.snapshot()}")
            return outcome
        }
    }

    private fun identity(signature: CompilerSignatureDocument): String =
        when (signature) {
            is CompilerSignatureDocument.Function -> signature.qualifiedIdentity.value
            is CompilerSignatureDocument.Property,
            is CompilerSignatureDocument.LocalFunction,
            is CompilerSignatureDocument.LocalProperty,
            is CompilerSignatureDocument.AnonymousObject,
            is CompilerSignatureDocument.TypeAlias,
            is CompilerSignatureDocument.ClassLike,
            is CompilerSignatureDocument.EnumEntry -> error("The fixture expects named function identities")
        }
}

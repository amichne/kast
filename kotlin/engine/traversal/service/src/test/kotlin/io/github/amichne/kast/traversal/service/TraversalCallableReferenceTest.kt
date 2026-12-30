package io.github.amichne.kast.traversal.service

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackReferenceReceiver
import io.github.amichne.kast.relation.contract.CallbackReferenceReceivers
import io.github.amichne.kast.relation.contract.CallbackResultProjection
import io.github.amichne.kast.relation.contract.NamedCallbackReference
import io.github.amichne.kast.relation.contract.NamedCallbackReferenceFlow
import io.github.amichne.kast.relation.contract.NamedReferenceSubject
import io.github.amichne.kast.relation.contract.RelationCallableBody
import io.github.amichne.kast.relation.contract.RelationCallableObservation
import io.github.amichne.kast.relation.contract.RelationCallableTarget
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.traversal.contract.TraversalCallableObservation
import io.github.amichne.kast.traversal.contract.TraversalCallableObservationFailure
import io.github.amichne.kast.traversal.contract.TraversalDepth
import io.github.amichne.kast.traversal.contract.TraversalFrontierEntry
import io.github.amichne.kast.traversal.contract.TraversalNode
import io.github.amichne.kast.traversal.contract.TraversalPlan
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class TraversalCallableReferenceTest {
    @Test
    fun `a callers walk retains a reference to the subject in another function`() {
        val fixture = TraversalTestFixture()
        val target = fixture.selector("parse", 10)
        val plan = TraversalPlan.start(target, RelationMeaning.Callers, fixture.plan(target).budget).refined()
        val entry = TraversalFrontierEntry.create(plan, TraversalNode.start(target), TraversalDepth.Zero).refined()
        val reference = fixture.callerReference(target)

        val retained = TraversalCallableObservation.create(plan, entry, reference).refined()

        assertEquals(entry, retained.entry)
        assertEquals(reference, retained.observation)
    }

    @Test
    fun `a callees walk rejects callers evidence for the same subject`() {
        val fixture = TraversalTestFixture()
        val target = fixture.selector("parse", 10)
        val plan = fixture.plan(target)
        val entry = TraversalFrontierEntry.create(plan, TraversalNode.start(target), TraversalDepth.Zero).refined()

        assertEquals(
            Refinement.Rejected(TraversalCallableObservationFailure.MEANING_MISMATCH),
            TraversalCallableObservation.create(plan, entry, fixture.callerReference(target)),
        )
    }

    @Test
    fun `a caller reference and its original frontier cannot be replayed in a callees plan`() {
        val fixture = TraversalTestFixture()
        val target = fixture.selector("parse", 10)
        val callees = fixture.plan(target)
        val callers = TraversalPlan.start(target, RelationMeaning.Callers, callees.budget).refined()
        val entry = TraversalFrontierEntry.create(callers, TraversalNode.start(target), TraversalDepth.Zero).refined()

        assertEquals(
            Refinement.Rejected(TraversalCallableObservationFailure.MEANING_MISMATCH),
            TraversalCallableObservation.create(callees, entry, fixture.callerReference(target)),
        )
    }

    private fun TraversalTestFixture.callerReference(target: SymbolSelector): RelationCallableObservation {
        val request = RelationRequest.start(target, RelationMeaning.Callers, relationBudget())
        val owner = CompilerGroundedSymbolEvidence.fromSelector(selector("store", 20))
        val occurrence = RelationOccurrence.fromBoundary(owner.file, 22, 23).refined()
        val reference =
            NamedCallbackReference.fromCompiler(
                    occurrence = occurrence,
                    target = endpoint(request.subject, target),
                    receivers =
                        CallbackReferenceReceivers(CallbackReferenceReceiver.Absent, CallbackReferenceReceiver.Absent),
                    flow = NamedCallbackReferenceFlow.Unavailable(CallbackInvocationFlowCause.STORED_CALLBACK),
                )
                .refined()
        return RelationCallableObservation.fromNativeBoundary(
                request = request,
                occurrence = occurrence,
                lexicalOwner = owner,
                body = RelationCallableBody.Named.fromCompiler(owner).refined(),
                target =
                    RelationCallableTarget.NamedReference(
                        reference,
                        CallbackResultProjection.Unproven(CallbackInvocationFlowCause.OUTSIDE_DOMAIN),
                        NamedReferenceSubject.CALLABLE,
                    ),
            )
            .refined()
    }
}

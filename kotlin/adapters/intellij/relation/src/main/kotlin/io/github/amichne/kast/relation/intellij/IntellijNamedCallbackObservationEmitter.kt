package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.NamedReferenceSubject
import io.github.amichne.kast.relation.contract.RelationCallableObservation
import io.github.amichne.kast.relation.contract.RelationCallableTarget
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression

internal class IntellijNamedCallbackObservationEmitter(
    private val context: IntellijCallbackFlowContext,
    private val projection: IntellijK2RelationProjection,
    private val collector: IntellijRelationCollector,
    private val incomplete: (CalleeProviderItem, RelationLimitation) -> Boolean,
    summaries: CallbackParameterSummaries,
    private val resultProjection: IntellijCallbackResultProjection,
) {
    private val request = context.scope.request
    private val observation = summaries.observation
    private val referenceReader = IntellijNamedCallbackReference(context, summaries)

    /**
     * A callers read admits a callable value only with [identity]: a class subject confirms the constructor's class
     * first, and every other subject revalidates the referenced callable. A different target spends no evidence.
     */
    fun retain(
        candidate: CalleeProviderItem.Reference,
        identity: CallableValueIdentity = CallableValueIdentity.ExactSubject,
    ): Boolean {
        val expression =
            candidate.reference.element.parent as? org.jetbrains.kotlin.psi.KtCallableReferenceExpression
                ?: return incomplete(candidate, RelationLimitation.UNSUPPORTED_ITEM)
        when (identity) {
            CallableValueIdentity.ExactSubject -> Unit
            is CallableValueIdentity.Construction ->
                when (projection.confirmTarget(identity.construction).observedBy(observation)) {
                    IntellijK2TargetConfirmation.EXACT_SUBJECT -> Unit
                    IntellijK2TargetConfirmation.DIFFERENT_SYMBOL -> return collector.dismissProviderItem()
                    IntellijK2TargetConfirmation.UNRESOLVED ->
                        return incomplete(candidate, RelationLimitation.UNRESOLVED_TARGET)
                }
        }
        val owner =
            when (val projected = owner(expression)) {
                is Refinement.Refined -> projected.value
                is Refinement.Rejected -> return incomplete(candidate, projected.failure)
            }
        val reference =
            when (val read = referenceReader.read(expression, owner)) {
                is Refinement.Refined ->
                    read.value.also {
                        observation.count(
                            io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
                                .NAMED_CALLBACK_REFERENCES_CONFIRMED
                        )
                    }
                is Refinement.Rejected -> {
                    observation.count(
                        io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
                            .NAMED_CALLBACK_REFERENCES_REJECTED
                    )
                    return unavailable(candidate, expression, owner, read.failure)
                }
            }
        return retainReference(candidate, expression, owner, reference, identity)
    }

    private fun retainReference(
        candidate: CalleeProviderItem.Reference,
        expression: KtCallableReferenceExpression,
        owner: CompilerGroundedSymbolEvidence,
        reference: io.github.amichne.kast.relation.contract.NamedCallbackReference,
        identity: CallableValueIdentity,
    ): Boolean {
        if (
            request.meaning == io.github.amichne.kast.relation.contract.RelationMeaning.Callers &&
                !names(identity, reference)
        )
            return collector.dismissProviderItem()
        val body = context.owner(expression) ?: return incomplete(candidate, RelationLimitation.UNSUPPORTED_ITEM)
        val target =
            when (
                val selected =
                    resultProjection.callable(
                        RelationCallableTarget.NamedReference(
                            reference,
                            io.github.amichne.kast.relation.contract.CallbackResultProjection.Unproven(
                                CallbackInvocationFlowCause.OUTSIDE_DOMAIN
                            ),
                            identity.subject(),
                        )
                    )
            ) {
                is CallbackCallableProjectionRead.Kept -> selected.target
                CallbackCallableProjectionRead.Excluded -> return collector.dismissProviderItem()
            }
        return when (
            val admitted =
                RelationCallableObservation.fromNativeBoundary(
                    request,
                    reference.occurrence,
                    owner,
                    body,
                    target,
                )
        ) {
            is Refinement.Refined -> collector.acceptCallableObservation(admitted.value)
            is Refinement.Rejected -> collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
        }
    }

    private fun CallableValueIdentity.subject(): NamedReferenceSubject =
        when (this) {
            CallableValueIdentity.ExactSubject -> NamedReferenceSubject.CALLABLE
            is CallableValueIdentity.Construction -> NamedReferenceSubject.CONSTRUCTION
        }

    /** A confirmed construction names the class subject; any other reference names the subject only as its target. */
    private fun names(
        identity: CallableValueIdentity,
        reference: io.github.amichne.kast.relation.contract.NamedCallbackReference,
    ): Boolean =
        when (identity) {
            is CallableValueIdentity.Construction -> true
            CallableValueIdentity.ExactSubject ->
                io.github.amichne.kast.relation.contract.RevalidatedRelationEndpoint.validate(
                    request.subject,
                    reference.target.evidence,
                ) is Refinement.Refined
        }

    private fun owner(
        expression: KtCallableReferenceExpression
    ): Refinement<CompilerGroundedSymbolEvidence, RelationLimitation> {
        val lexical =
            when (val owner = expression.nearestDeclaration()) {
                is ContainingDeclaration.Deferred -> owner.enclosingDeclaration()
                is ContainingDeclaration.Found,
                ContainingDeclaration.Unsupported -> owner
            }
                as? ContainingDeclaration.Found ?: return Refinement.Rejected(RelationLimitation.UNSUPPORTED_ITEM)
        return when (val projected = projection.project(lexical.declaration)) {
            is IntellijRelationDeclarationProjection.Projected -> Refinement.Refined(projected.evidence)
            IntellijRelationDeclarationProjection.Unsupported ->
                return Refinement.Rejected(RelationLimitation.UNSUPPORTED_ITEM)
        }
    }

    private fun unavailable(
        candidate: CalleeProviderItem.Reference,
        expression: KtCallableReferenceExpression,
        owner: CompilerGroundedSymbolEvidence,
        cause: CallbackInvocationFlowCause,
    ): Boolean {
        val occurrence =
            context.occurrence(expression) ?: return incomplete(candidate, RelationLimitation.UNSUPPORTED_ITEM)
        val body = context.owner(expression) ?: return incomplete(candidate, RelationLimitation.UNSUPPORTED_ITEM)
        return when (
            val unavailable =
                RelationCallableObservation.fromNativeBoundary(
                    request,
                    occurrence,
                    owner,
                    body,
                    RelationCallableTarget.UnavailableReference(cause),
                )
        ) {
            is Refinement.Refined -> collector.acceptCallableObservation(unavailable.value)
            is Refinement.Rejected -> incomplete(candidate, RelationLimitation.PROVIDER_INCOMPLETE)
        }
    }
}

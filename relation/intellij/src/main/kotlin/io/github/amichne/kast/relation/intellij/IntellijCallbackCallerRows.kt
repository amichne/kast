package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackCallerRow
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.RelationCallbackObservation
import io.github.amichne.kast.relation.contract.RelationCallerAttribution
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationProducer
import io.github.amichne.kast.relation.contract.RelationRequest

/**
 * Turns a proven callback edge into a CALLERS fact. The fact names the declaration the row rule names and keeps the
 * observation that proves it. An invoker row seeds IMPACT from the lexical owner, which makes the call.
 *
 * The contract places the lexical owner inside the destination. An invoker can be declared elsewhere; a row that would
 * name an invoker outside the destination omits the item, because the observation alone cannot show why it has no row.
 */
internal class IntellijCallbackCallerRows(
    private val request: RelationRequest,
    private val projection: IntellijK2RelationProjection,
    private val factEmitter: IntellijRelationFactEmitter,
    private val destination: IntellijCallbackResultProjection,
    private val omit: (RelationLimitation, com.intellij.psi.PsiElement, com.intellij.openapi.util.TextRange) -> Boolean,
) {
    fun emit(
        reference: PsiReference,
        target: PsiNamedElement,
        observation: RelationCallbackObservation,
        row: CallbackCallerRow.Named,
    ): Boolean {
        when (val admitted = admitSource(row)) {
            null -> Unit
            else -> return omit(admitted, reference.element, reference.rangeInElement)
        }
        val producer =
            when (val read = producer(reference, target, observation, row.attribution)) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return omit(read.failure, reference.element, reference.rangeInElement)
            }
        return factEmitter.emitCallbackRow(
            row.source,
            reference.element,
            reference.rangeInElement,
            observation,
            producer,
            row.attribution,
        )
    }

    /** The limitation that omits the row, or null when the destination admits the declaration the row names. */
    private fun admitSource(row: CallbackCallerRow.Named): RelationLimitation? =
        when (row.attribution) {
            RelationCallerAttribution.Lexical,
            is RelationCallerAttribution.CallbackInPlace,
            RelationCallerAttribution.CallbackDeferred -> null
            is RelationCallerAttribution.CallbackInvoker ->
                when (val read = destination.declaration(row.source)) {
                    is CallbackResultProjectionRead.Admitted -> null
                    CallbackResultProjectionRead.Excluded -> RelationLimitation.UNSUPPORTED_ITEM
                    is CallbackResultProjectionRead.Unproven -> read.cause.limitation()
                }
        }

    private fun producer(
        reference: PsiReference,
        target: PsiNamedElement,
        observation: RelationCallbackObservation,
        attribution: RelationCallerAttribution,
    ): Refinement<RelationProducer, RelationLimitation> {
        val producer = projection.producer(reference, target, request)
        if (producer !is RelationProducer.Seedable) return Refinement.Refined(producer)
        return when (attribution) {
            is RelationCallerAttribution.CallbackInvoker ->
                when (
                    val owner =
                        RelationEndpoint.resolve(
                            request.subject.lease,
                            request.searchScope,
                            observation.lexicalOwner,
                            request.searchConstraints,
                        )
                ) {
                    is Refinement.Refined -> Refinement.Refined(producer.copy(owner = owner.value))
                    is Refinement.Rejected -> Refinement.Rejected(RelationLimitation.UNSUPPORTED_ITEM)
                }
            RelationCallerAttribution.Lexical,
            is RelationCallerAttribution.CallbackInPlace,
            RelationCallerAttribution.CallbackDeferred -> Refinement.Refined(producer)
        }
    }
}

/** A budget cause keeps its own limitation; any other cause leaves the provider read incomplete. */
private fun CallbackInvocationFlowCause.limitation(): RelationLimitation =
    when (this) {
        CallbackInvocationFlowCause.WORK_LIMIT_REACHED -> RelationLimitation.WORK_LIMIT_REACHED
        CallbackInvocationFlowCause.TIME_LIMIT_REACHED -> RelationLimitation.TIME_LIMIT_REACHED
        CallbackInvocationFlowCause.RESULT_LIMIT_REACHED -> RelationLimitation.RESULT_LIMIT_REACHED
        CallbackInvocationFlowCause.BYTE_LIMIT_REACHED -> RelationLimitation.BYTE_LIMIT_REACHED
        CallbackInvocationFlowCause.FINALLY_UNSUPPORTED,
        CallbackInvocationFlowCause.ABRUPT_COMPLETION,
        CallbackInvocationFlowCause.STORED_CALLBACK,
        CallbackInvocationFlowCause.RETURNED_CALLBACK,
        CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY,
        CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE,
        CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING,
        CallbackInvocationFlowCause.SUPPLIER_TARGET_MISMATCH,
        CallbackInvocationFlowCause.SUPPLIER_INVOCATION_UNAVAILABLE,
        CallbackInvocationFlowCause.SUPPLIER_INVOCATION_MISMATCH,
        CallbackInvocationFlowCause.SUPPLIER_BINDING_REJECTED,
        CallbackInvocationFlowCause.SUPPLIER_ARGUMENT_UNAVAILABLE,
        CallbackInvocationFlowCause.UNRESOLVED_PARAMETER_REFERENCE,
        CallbackInvocationFlowCause.EXTERNAL_CALLABLE,
        CallbackInvocationFlowCause.OUTSIDE_DOMAIN,
        CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN,
        CallbackInvocationFlowCause.DEPENDENCY_DEFERRED_MODEL_UNPROVEN,
        CallbackInvocationFlowCause.DEPENDENCY_BINARY_UNAVAILABLE,
        CallbackInvocationFlowCause.DEPENDENCY_BINARY_CHANGED,
        CallbackInvocationFlowCause.DEPENDENCY_TARGET_UNAVAILABLE,
        CallbackInvocationFlowCause.PARAMETER_ESCAPES,
        CallbackInvocationFlowCause.CALLBACK_CYCLE,
        CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION,
        CallbackInvocationFlowCause.NO_INVOCATION_PROVEN,
        CallbackInvocationFlowCause.PACK_RULE_CONTRADICTED -> RelationLimitation.PROVIDER_INCOMPLETE
    }

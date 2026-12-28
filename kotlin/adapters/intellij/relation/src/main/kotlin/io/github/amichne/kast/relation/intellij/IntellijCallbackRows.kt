package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.CallbackRow
import io.github.amichne.kast.relation.contract.RelationCallbackObservation
import io.github.amichne.kast.relation.contract.RelationCallerAttribution
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationProducer

/**
 * Turns a proven callback edge into a CALLERS or CALLEES fact. The fact names the declarations the row rule names and
 * keeps the observation that proves it. An invoker row seeds IMPACT from the lexical owner, which makes the call.
 */
internal class IntellijCallbackRows(
    private val callbackSources: CompiledRelationScope,
    private val projection: IntellijK2RelationProjection,
    private val factEmitter: IntellijRelationFactEmitter,
    private val omit: (RelationLimitation, com.intellij.psi.PsiElement, com.intellij.openapi.util.TextRange) -> Boolean,
) {
    fun emit(
        reference: PsiReference,
        target: PsiNamedElement,
        observation: RelationCallbackObservation,
        row: CallbackRow.Named,
    ): Boolean {
        val read =
            when (observation.meaning) {
                RelationMeaning.Callers -> producer(reference, target, observation, row.attribution)
                // Only a caller fact examines the invocation of its subject.
                RelationMeaning.Callees -> Refinement.Refined(RelationProducer.Unassessed)
            }
        val producer =
            when (read) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return omit(read.failure, reference.element, reference.rangeInElement)
            }
        return factEmitter.emitCallbackRow(
            row,
            reference.element,
            reference.rangeInElement,
            observation,
            producer,
        )
    }

    private fun producer(
        reference: PsiReference,
        target: PsiNamedElement,
        observation: RelationCallbackObservation,
        attribution: RelationCallerAttribution,
    ): Refinement<RelationProducer, RelationLimitation> {
        val request = callbackSources.request
        val producer = projection.producer(reference, target, request)
        if (producer !is RelationProducer.Seedable) return Refinement.Refined(producer)
        return when (attribution) {
            is RelationCallerAttribution.CallbackInvoker ->
                when (
                    val owner =
                        RelationEndpoint.resolve(
                            request.subject.lease,
                            callbackSources.selectedScope,
                            observation.lexicalOwner,
                            callbackSources.constraints,
                        )
                ) {
                    is Refinement.Refined -> Refinement.Refined(producer.copy(owner = owner.value))
                    is Refinement.Rejected -> Refinement.Rejected(RelationLimitation.UNSUPPORTED_ITEM)
                }
            RelationCallerAttribution.Lexical,
            is RelationCallerAttribution.CallbackInPlace,
            is RelationCallerAttribution.CallbackDeferred -> Refinement.Refined(producer)
        }
    }
}

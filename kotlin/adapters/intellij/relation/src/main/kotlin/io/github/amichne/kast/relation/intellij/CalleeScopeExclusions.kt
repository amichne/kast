package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationOmissionSample
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationScopeExclusion
import io.github.amichne.kast.relation.contract.RelationScopeExclusionReason

/** Records a proven callee outside the requested scope, so that the read names it and does not follow it. */
internal class CalleeScopeExclusions(
    private val request: RelationRequest,
    private val projection: IntellijK2RelationProjection,
    private val collector: IntellijRelationCollector,
    private val omit: (RelationLimitation, PsiReference) -> Boolean,
) {
    fun exclude(target: PsiNamedElement, reference: PsiReference, reason: RelationScopeExclusionReason): Boolean {
        val evidence =
            when (val projected = projection.project(target)) {
                is IntellijRelationDeclarationProjection.Projected -> projected.evidence
                IntellijRelationDeclarationProjection.Unsupported ->
                    return omit(RelationLimitation.UNSUPPORTED_ITEM, reference)
            }
        val occurrence =
            when (val sample = projection.omissionSample(reference.element, reference.rangeInElement)) {
                is RelationOmissionSample.Located -> sample.occurrence
                RelationOmissionSample.Unavailable -> return omit(RelationLimitation.UNSUPPORTED_ITEM, reference)
            }
        return when (
            val excluded =
                RelationScopeExclusion.fromNativeBoundary(
                    request = request,
                    occurrence = occurrence,
                    target = evidence,
                    reason = reason,
                )
        ) {
            is Refinement.Refined -> collector.acceptScopeExclusion(excluded.value)
            is Refinement.Rejected -> collector.blockPartition(RelationLimitation.PROVIDER_INCOMPLETE)
        }
    }
}

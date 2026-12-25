package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationOmissionSample
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.RelationScopeExclusion
import io.github.amichne.kast.relation.contract.RelationScopeExclusionReason

/** Records a proven target outside the requested scope, so that the read names it and does not follow it. */
internal class RelationScopeExclusions(
    private val request: RelationRequest,
    private val projection: IntellijK2RelationProjection,
    private val collector: IntellijRelationCollector,
    private val omit: (RelationLimitation, PsiElement, TextRange) -> Boolean,
) {
    /** The callee of [reference] is outside the requested scope. */
    fun exclude(target: PsiNamedElement, reference: PsiReference, reason: RelationScopeExclusionReason): Boolean =
        exclude(target = target, site = reference.element, range = reference.rangeInElement, reason = reason)

    /** [subject] overrides, implements or extends a declaration of a library. The subject itself is the occurrence. */
    fun excludeLibrarySuper(subject: PsiNamedElement, target: PsiNamedElement): Boolean =
        exclude(
            target = target,
            site = subject,
            range = TextRange(0, subject.textLength),
            reason = RelationScopeExclusionReason.LIBRARY_POLICY,
        )

    private fun exclude(
        target: PsiNamedElement,
        site: PsiElement,
        range: TextRange,
        reason: RelationScopeExclusionReason,
    ): Boolean {
        val evidence =
            when (val projected = projection.project(target)) {
                is IntellijRelationDeclarationProjection.Projected -> projected.evidence
                IntellijRelationDeclarationProjection.Unsupported ->
                    return omit(RelationLimitation.UNSUPPORTED_ITEM, site, range)
            }
        val occurrence =
            when (val sample = projection.omissionSample(site, range)) {
                is RelationOmissionSample.Located -> sample.occurrence
                RelationOmissionSample.Unavailable -> return omit(RelationLimitation.UNSUPPORTED_ITEM, site, range)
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

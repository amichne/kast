package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.ValueFlowRequest
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.psi.KtImportDirective

/** The existing bounded locator inventory separates native reference callbacks from K2 caller refinement. */
internal class NativeValueCallerReferences(
    private val request: ValueFlowRequest,
    private val scope: CompiledRelationScope,
    private val projection: IntellijK2RelationProjection,
    private val allowance: IntellijRelationAllowance,
) {
    fun read(
        declaration: PsiNamedElement,
        callable: RelationEndpoint,
        process: (PsiReference) -> Boolean,
        consume: (NativeValueReturnEffect) -> Boolean,
    ): Boolean {
        val question =
            RelationRequest.start(
                subject = callable,
                meaning = RelationMeaning.References,
                budget = request.budget,
                boundary = request.boundary,
            )
        val selected =
            when (val value = scope.forRequest(question)) {
                is Refinement.Refined -> value.value
                is Refinement.Rejected ->
                    return consume(
                        NativeValueReturnEffect.Rejected(
                            value.failure,
                            io.github.amichne.kast.relation.contract.ValueNativeRelationOrigin.RETURN_CALLER_REFERENCES,
                        )
                    )
            }
        val collector =
            IntellijRelationCollector(
                request = question,
                observation = projection.observation,
                limits = projection.limits,
                allowance = allowance,
            )
        val termination =
            references(
                question = question,
                selected = selected,
                declaration = declaration,
                collector = collector,
                process = process,
            )
        return when (val compiled = collector.finish(termination)) {
            is RelationCompilation.Complete -> true
            is RelationCompilation.Qualified -> {
                val _ = consume(NativeValueReturnEffect.InventoryIncomplete(compiled.coverage.limitations))
                false
            }
            is RelationCompilation.Rejected ->
                consume(
                    NativeValueReturnEffect.Rejected(
                        compiled.reason,
                        io.github.amichne.kast.relation.contract.ValueNativeRelationOrigin.RETURN_CALLER_REFERENCES,
                    )
                )
        }
    }

    private fun references(
        question: RelationRequest,
        selected: CompiledRelationScope,
        declaration: PsiNamedElement,
        collector: IntellijRelationCollector,
        process: (PsiReference) -> Boolean,
    ): IntellijRelationTermination {
        val plan =
            IntellijRelationPlan.References(
                declaration,
                question.subject,
                IntellijReferenceConfirmationPlan.ExactSymbol(IntellijExactReferenceShape.ANY),
            )
        return callerReferenceTermination(
            IntellijRetainedRelationRead(
                    project = declaration.project,
                    scope = selected,
                    projection = projection,
                    limits = projection.limits,
                    observation = projection.observation,
                    cancellationCheck = ProgressManager::checkCanceled,
                    conventionSites =
                        when (val syntax = declaration.conventionSyntax()) {
                            null -> ConventionSiteSearch.None
                            is ConventionSiteSyntax ->
                                projection.observation.conventionSiteInventory(
                                    project = declaration.project,
                                    subject = declaration,
                                    syntax = syntax,
                                    searched = selected,
                                )
                        },
                    admitsReference = ::valueCallerReference,
                )
                .references(
                    request = question,
                    subject = declaration,
                    collector = collector,
                    process = { reference ->
                        val continued = isOtherConventionCall(reference, plan) || process(reference)
                        val dismissed = collector.dismissProviderItem()
                        continued && dismissed
                    },
                    counterparts = SubjectCounterparts.None,
                )
        )
    }

    /** The inventory holds each site of the declaration's call syntax. K2 separates the calls of other declarations. */
    private fun isOtherConventionCall(reference: PsiReference, plan: IntellijRelationPlan.References): Boolean =
        plan.conventionSyntax != null &&
            reference is KtReference &&
            reference.element.isConventionCallSite() &&
            projection.confirmReferenceTarget(reference, plan) == IntellijReferenceTargetResult.Different
}

private fun valueCallerReference(reference: PsiReference): Boolean =
    PsiTreeUtil.getParentOfType(reference.element, KtImportDirective::class.java, false) == null

private fun callerReferenceTermination(termination: ProviderTermination): IntellijRelationTermination =
    when (termination) {
        ProviderTermination.TERMINAL -> IntellijRelationTermination.Terminal
        ProviderTermination.HALTED ->
            IntellijRelationTermination.TerminalIncomplete(setOf(RelationLimitation.PROVIDER_INCOMPLETE))
    }

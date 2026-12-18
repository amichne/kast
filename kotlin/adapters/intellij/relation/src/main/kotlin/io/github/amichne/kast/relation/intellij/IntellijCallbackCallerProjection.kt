@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiReference
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.resolution.KaErrorCallInfo
import org.jetbrains.kotlin.analysis.api.resolution.KaFunctionCall
import org.jetbrains.kotlin.analysis.api.resolution.successfulCallOrNull
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.types.KaFunctionType
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtExpression

/** Auxiliary references can prove callback invocation sites. They cannot emit ordinary named caller edges. */
internal class IntellijCallbackCallerProjection(
    private val projection: IntellijK2RelationProjection,
    private val callbacks: IntellijCallbackObservationEmitter,
    private val callables: IntellijCallableObservationEmitter,
    private val collector: IntellijRelationCollector,
    private val observation: io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation,
) {
    fun read(plan: IntellijRelationPlan.References, reference: PsiReference): Boolean {
        val kotlin =
            reference as? KtReference ?: return collector.examineIncomplete(RelationLimitation.UNSUPPORTED_ITEM)
        val supply = kotlin.callableReferenceExpression()?.let { classifyCallableReferenceSupply(kotlin, observation) }
        val admitted =
            when (supply) {
                is CallableReferenceSupply.Value ->
                    return callables.retainNamedReference(
                        CalleeProviderItem.Reference(kotlin, reference.element.nearestDeclaration()),
                        plan.valueIdentity(supply),
                    )
                // An inlined reference is a call. Outside the destination, only a callback body can make it evidence.
                is CallableReferenceSupply.Inlined ->
                    if (reference.element.nearestDeclaration() is ContainingDeclaration.Deferred)
                        plan.admitInlined(supply, observation)
                    else return collector.dismissProviderItem()
                null ->
                    when (val admission = plan.admit(kotlin, observation)) {
                        IntellijRelationReferenceAdmission.Skipped -> return collector.dismissProviderItem()
                        is IntellijRelationReferenceAdmission.Admitted -> admission
                    }
            }
        val confirmation = projection.confirmTarget(admitted).observedBy(observation)
        when (confirmation) {
            IntellijK2TargetConfirmation.DIFFERENT_SYMBOL -> return collector.dismissProviderItem()
            IntellijK2TargetConfirmation.UNRESOLVED -> {
                if (isNamedLibraryInlineArgument(reference, confirmation)) return excludeArgument()
                return collector.examineIncomplete(
                    RelationLimitation.UNRESOLVED_TARGET,
                    projection.omissionSample(reference.element, reference.rangeInElement),
                )
            }
            IntellijK2TargetConfirmation.EXACT_SUBJECT -> Unit
        }
        val policy =
            when (val owner = reference.element.nearestSupportedCallable(projection)) {
                is SupportedContainingDeclaration.Found -> {
                    if (isNamedLibraryInlineArgument(reference, confirmation)) return excludeArgument()
                    NativeCallbackPolicy.Inline
                }
                is SupportedContainingDeclaration.Excluded -> NativeCallbackPolicy.Excluded(owner.evidence)
                SupportedContainingDeclaration.Unresolved ->
                    NativeCallbackPolicy.Unavailable(CallOwnershipFailure.UnresolvedArgumentMapping)
                SupportedContainingDeclaration.Unsupported ->
                    NativeCallbackPolicy.Unavailable(CallOwnershipFailure.UnsupportedBoundary)
            }
        return callbacks.retain(reference, plan.subject, policy)
    }

    private fun excludeArgument(): Boolean {
        observation.count(IntellijReadCounter.CALLBACK_RESULTS_EXCLUDED)
        return collector.dismissProviderItem()
    }

    /** An excluded named supplier's inline binary argument has no imported-source formal invocation site. */
    private fun isNamedLibraryInlineArgument(
        reference: PsiReference,
        confirmation: IntellijK2TargetConfirmation,
    ): Boolean {
        val deferred = reference.element.nearestDeclaration() as? ContainingDeclaration.Deferred ?: return false
        val supply =
            classifyCallbackFunctionSupply(deferred.boundary) as? IntellijCallbackLambdaSupply.Argument ?: return false
        val call = supplyingCallbackCall(supply.argument) ?: return false
        if (call.nearestDeclaration() !is ContainingDeclaration.Found) return false
        if (confirmation == IntellijK2TargetConfirmation.UNRESOLVED)
            return call.excludesSourceInvoker(supply.expression)
        return when (val mapped = nativeArgumentBinding(call, supply.expression, observation)) {
            is Refinement.Refined -> mapped.value.origin == KaSymbolOrigin.LIBRARY
            is Refinement.Rejected -> false
        }
    }

    /**
     * A broken inner receiver can prevent inference of the result of an outer inline function. Require the
     * independently resolved callee and the sole mapped candidate to agree on a binary inline function. This excludes a
     * source invoker only for the outside argument. An error call never supplies a caller or an effect.
     */
    private fun KtCallElement.excludesSourceInvoker(argument: KtExpression): Boolean =
        observation.observedAnalyze(this) {
            val callee =
                calleeExpression?.mainReference?.resolveToSymbols()?.singleOrNull() as? KaNamedFunctionSymbol
                    ?: return@observedAnalyze false
            if (callee.origin != KaSymbolOrigin.LIBRARY || !callee.isInline) return@observedAnalyze false
            val call = resolveToCall() ?: return@observedAnalyze false
            val candidate =
                call.successfulCallOrNull<KaFunctionCall<*>>()
                    ?: ((call as? KaErrorCallInfo)?.candidateCalls?.singleOrNull() as? KaFunctionCall<*>)
                    ?: return@observedAnalyze false
            if (candidate.signature.symbol != callee) return@observedAnalyze false
            val parameter = candidate.valueArgumentMapping[argument]?.symbol ?: return@observedAnalyze false
            classifyInlineCallback(
                callee.isInline,
                parameter.isNoinline,
                parameter.isCrossinline,
                parameter.returnType is KaFunctionType,
            ) == InlineCallbackClassification.INLINE
        }

    companion object {
        /** Only native reference shape and lexical containment run before candidate capacity. */
        fun isCandidate(reference: PsiReference): Boolean =
            reference is KtReference &&
                (reference.element.parent is KtCallableReferenceExpression ||
                    reference.element.nearestDeclaration() is ContainingDeclaration.Deferred) ||
                generateSequence(reference.element) { it.parent }
                    .any { element ->
                        element is com.intellij.psi.PsiLambdaExpression ||
                            element is com.intellij.psi.PsiMethodReferenceExpression
                    }
    }
}

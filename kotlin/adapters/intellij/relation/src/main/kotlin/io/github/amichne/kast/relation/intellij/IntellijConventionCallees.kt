package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationProducer
import io.github.amichne.kast.relation.contract.RelationProducerUnseedable
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze

/** Convention sites become ordinary callees only after K2 selects one source target for their role. */
internal class IntellijConventionCallees(
    private val request: RelationRequest,
    private val projection: IntellijK2RelationProjection,
    private val collector: IntellijRelationCollector,
    private val observation: IntellijReadObservation,
    private val incomplete: (CalleeProviderItem, RelationLimitation) -> Boolean,
    private val found: (CalleeProviderItem.Convention, PsiNamedElement) -> Boolean,
) {
    fun process(candidate: CalleeProviderItem.Convention): Boolean =
        when (val selected = projection.resolveConvention(candidate.reference, candidate.role)) {
            ConventionCallTarget.NoCall -> collector.dismissProviderItem()
            ConventionCallTarget.Binary -> dismissBinary(candidate)
            is ConventionCallTarget.Selected ->
                when (val target = selected.declaration) {
                    is IntellijK2ResolvedDeclaration.Found -> {
                        observation.count(IntellijReadCounter.RELATION_K2_CONFIRMED_TARGETS)
                        found(candidate, target.declaration)
                    }
                    is IntellijK2ResolvedDeclaration.SourceLess,
                    is IntellijK2ResolvedDeclaration.Unsupported ->
                        incomplete(candidate, RelationLimitation.UNSUPPORTED_ITEM)
                    IntellijK2ResolvedDeclaration.InvokeReceiver,
                    is IntellijK2ResolvedDeclaration.FunctionInvocation,
                    is IntellijK2ResolvedDeclaration.ParameterInvocation,
                    IntellijK2ResolvedDeclaration.Unresolved -> {
                        observation.count(IntellijReadCounter.RELATION_K2_UNAVAILABLE_TARGETS)
                        incomplete(candidate, RelationLimitation.UNRESOLVED_TARGET)
                    }
                }
        }

    /** Operators on binary types must not consume the capacity of a domain that excludes libraries. */
    private fun dismissBinary(candidate: CalleeProviderItem.Convention): Boolean {
        if ((request.searchScope as? SymbolSearchScope.Workspace)?.libraries == SymbolLibraryPolicy.INCLUDE)
            return incomplete(candidate, RelationLimitation.UNSUPPORTED_ITEM)
        observation.count(IntellijReadCounter.SCOPE_FILTERED)
        return collector.dismissProviderItem()
    }
}

internal fun CallOwnershipFailure.callbackPolicy(): NativeCallbackPolicy =
    when (this) {
        is CallOwnershipFailure.ExcludedCallback -> NativeCallbackPolicy.Excluded(this)
        is CallOwnershipFailure.Incomplete -> NativeCallbackPolicy.Unavailable(this)
    }

/**
 * Proof transition: `(PsiReference, PsiNamedElement) -> RelationProducer`.
 *
 * Separates an occurrence that does not invoke the subject from a value-producing invocation that no producer seed can
 * select. A Kotlin call to a Java method is a Kotlin call expression, so it is seedable like a call to Kotlin.
 */
internal fun IntellijK2RelationProjection.producer(
    reference: PsiReference,
    target: PsiNamedElement,
    request: RelationRequest,
): RelationProducer {
    // A call through a property or parameter invokes its value, not the subject itself.
    if (!target.isInvocable()) return RelationProducer.NotInvocation
    val element = reference.element
    if (element is com.intellij.psi.PsiJavaCodeReferenceElement) return javaCallSiteProducer(element)
    // A convention site is never the callee of the call expression that encloses it.
    if (element.isConventionCallSite()) return RelationProducer.Unseedable(RelationProducerUnseedable.CONVENTION_CALL)
    // Only an inlined callable reference reaches a caller fact; a reference passed as a value never does.
    if (
        reference is org.jetbrains.kotlin.idea.references.KtReference && reference.callableReferenceExpression() != null
    )
        return RelationProducer.Unseedable(RelationProducerUnseedable.INLINED_CALLABLE_REFERENCE)
    val call = calleeInvocation(element) ?: return RelationProducer.NotInvocation
    val invocation = sourceValueRange(call.valueInvocationExpression())
    return when (target) {
        is org.jetbrains.kotlin.psi.KtClass ->
            when (val constructor = constructorEndpoint(call, target, request)) {
                null -> RelationProducer.Unseedable(RelationProducerUnseedable.CONSTRUCTOR_UNAVAILABLE)
                else -> RelationProducer.Seedable(invocation, constructor)
            }
        is com.intellij.psi.PsiClass,
        is org.jetbrains.kotlin.psi.KtTypeAlias ->
            RelationProducer.Unseedable(RelationProducerUnseedable.CONSTRUCTOR_UNAVAILABLE)
        else -> RelationProducer.Seedable(invocation, constructor = null)
    }
}

private fun PsiNamedElement.isInvocable(): Boolean =
    this is org.jetbrains.kotlin.psi.KtNamedFunction ||
        this is org.jetbrains.kotlin.psi.KtConstructor<*> ||
        this is com.intellij.psi.PsiMethod ||
        this is org.jetbrains.kotlin.psi.KtClass ||
        this is com.intellij.psi.PsiClass ||
        this is org.jetbrains.kotlin.psi.KtTypeAlias

/** The Kotlin call expression whose callee is exactly [element], if any. */
private fun calleeInvocation(element: com.intellij.psi.PsiElement): org.jetbrains.kotlin.psi.KtCallExpression? {
    val call =
        com.intellij.psi.util.PsiTreeUtil.getParentOfType(
            element,
            org.jetbrains.kotlin.psi.KtCallExpression::class.java,
            false,
        ) ?: return null
    if (element !== call && call.calleeExpression?.textRange?.contains(element.textRange) != true) return null
    return call
}

private fun javaCallSiteProducer(element: com.intellij.psi.PsiJavaCodeReferenceElement): RelationProducer {
    val invoked =
        when (val parent = element.parent) {
            is com.intellij.psi.PsiMethodCallExpression -> parent.methodExpression === element
            is com.intellij.psi.PsiNewExpression -> parent.classReference === element
            else -> false
        }
    return if (invoked) RelationProducer.Unseedable(RelationProducerUnseedable.JAVA_CALL_SITE)
    else RelationProducer.NotInvocation
}

@OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)
internal fun IntellijK2RelationProjection.constructorEndpoint(
    call: org.jetbrains.kotlin.psi.KtCallExpression,
    target: org.jetbrains.kotlin.psi.KtClass,
    request: RelationRequest,
): RelationEndpoint? {
    val declaration =
        observation.observedAnalyze(call) {
            val symbol =
                call.resolveCall()?.signature?.symbol as? org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
            (symbol?.psi as? org.jetbrains.kotlin.psi.KtConstructor<*>)?.takeIf {
                it.getContainingClassOrObject() === target
            }
        } ?: return null
    val projected = project(declaration) as? IntellijRelationDeclarationProjection.Projected ?: return null
    return (RelationEndpoint.resolve(
            request.subject.lease,
            request.subject.scope,
            projected.evidence,
            request.subject.constraints,
        ) as? Refinement.Refined)
        ?.value
}

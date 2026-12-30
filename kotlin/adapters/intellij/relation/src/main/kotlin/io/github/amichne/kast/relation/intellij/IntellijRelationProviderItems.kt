package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.util.PsiUtilCore
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationProvenance
import io.github.amichne.kast.relation.contract.RelationProviderItemDescriptor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadTermination
import org.jetbrains.kotlin.analysis.api.analyze
import org.jetbrains.kotlin.analysis.api.resolution.successfulFunctionCallOrNull
import org.jetbrains.kotlin.analysis.api.resolution.symbol
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.name.CallableId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.name.StandardClassIds
import org.jetbrains.kotlin.psi.KtAnnotatedExpression
import org.jetbrains.kotlin.psi.KtCallElement
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtConstructorCalleeExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunction
import org.jetbrains.kotlin.psi.KtLabeledExpression
import org.jetbrains.kotlin.psi.KtLambdaExpression
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtPropertyDelegate
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.KtValueArgument
import org.jetbrains.kotlin.psi.KtValueArgumentList
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

internal sealed interface CallOwnershipFailure {
    sealed interface Incomplete : CallOwnershipFailure {
        val limitation: RelationLimitation
    }

    data object UnsupportedBoundary : Incomplete {
        override val limitation = RelationLimitation.UNSUPPORTED_ITEM
    }

    data object UnresolvedArgumentMapping : Incomplete {
        override val limitation = RelationLimitation.UNRESOLVED_TARGET
    }

    /** A lambda boundary that the owner does not run directly; its callback observation decides the caller row. */
    data class ExcludedCallback(
        val boundary: org.jetbrains.kotlin.psi.KtFunction,
        val reason: io.github.amichne.kast.relation.contract.CallbackExclusionReason,
    ) : CallOwnershipFailure
}

internal sealed interface ContainingDeclaration {
    data class Found(val declaration: PsiNamedElement) : ContainingDeclaration

    /** A function literal or anonymous function: its body runs only where the compiler proves it is invoked. */
    data class Deferred(val boundary: org.jetbrains.kotlin.psi.KtFunction) : ContainingDeclaration

    data object Unsupported : ContainingDeclaration
}

internal sealed interface SupportedContainingDeclaration {
    data class Found(val projection: IntellijRelationDeclarationProjection.Projected) : SupportedContainingDeclaration

    data object Unsupported : SupportedContainingDeclaration

    data object Unresolved : SupportedContainingDeclaration

    data class Excluded(val evidence: CallOwnershipFailure.ExcludedCallback) : SupportedContainingDeclaration
}

internal sealed interface OccurrenceProvenance {
    data class Found(val provenance: RelationProvenance) : OccurrenceProvenance

    data object Unsupported : OccurrenceProvenance
}

internal sealed interface KotlinCallReferences {
    data class Found(val references: List<KtReference>) : KotlinCallReferences

    /** The call has no called name, so its [ConventionCallRole.VALUE_INVOKE] target is its only callee. */
    data object ComputedValue : KotlinCallReferences

    data object Unresolved : KotlinCallReferences
}

internal sealed interface CalleeProviderItem {
    val owner: ContainingDeclaration

    data class Unresolved(val call: KtCallElement, override val owner: ContainingDeclaration) : CalleeProviderItem

    data class CallbackSupplies(val call: KtCallElement, override val owner: ContainingDeclaration) : CalleeProviderItem

    data class Reference(val reference: KtReference, override val owner: ContainingDeclaration) : CalleeProviderItem

    data class Convention(
        val reference: KtReference,
        val role: ConventionCallRole,
        override val owner: ContainingDeclaration,
    ) : CalleeProviderItem
}

internal enum class ProviderTermination {
    TERMINAL,
    HALTED,
}

internal enum class ProviderItemDisposition {
    READY,
    SKIPPED,
    HALTED,
}

internal fun providerItemDescriptor(
    element: PsiElement,
    relativeRange: com.intellij.openapi.util.TextRange,
    discriminator: String,
): RelationProviderItemDescriptor {
    val file = PsiUtilCore.getVirtualFile(element)?.url ?: "detached:${element.containingFile?.name}"
    val start = element.textRange.startOffset + relativeRange.startOffset
    val end = element.textRange.startOffset + relativeRange.endOffset
    val raw = "$discriminator\u0000$file\u0000$start\u0000$end"
    return when (val parsed = RelationProviderItemDescriptor.parse(raw)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("A native provider descriptor is never blank")
    }
}

/**
 * Local initializers execute in their enclosing callable; nested callable bodies keep their own owner. A property
 * accessor body executes as its property, so the property owns it.
 */
internal fun PsiElement.nearestDeclaration(
    observation: IntellijReadObservation = IntellijReadObservation.None
): ContainingDeclaration =
    lexicalDeclaration().also { owner ->
        when (owner) {
            is ContainingDeclaration.Found -> observation.count(IntellijReadCounter.RELATION_CALL_OWNERS_FOUND)
            is ContainingDeclaration.Deferred,
            ContainingDeclaration.Unsupported -> {
                observation.count(IntellijReadCounter.RELATION_CALL_OWNERS_UNAVAILABLE)
                observation.terminated(IntellijReadTermination.RELATION_CALL_OWNER_UNSUPPORTED)
            }
        }
    }

/**
 * The declaration that keeps the function values which this call receives. A class runs the call in `val value = lazy {
 * … }` and `by lazy { … }` when it is constructed, but the property keeps the lambda.
 */
internal fun PsiElement.suppliedDeclaration(): ContainingDeclaration =
    (this as? KtCallExpression)?.takeIf { it.callsLazy() }?.initializedProperty()?.let(ContainingDeclaration::Found)
        ?: nearestDeclaration()

private fun KtCallExpression.initializedProperty(): KtProperty? {
    val site =
        generateSequence(parent) { it.parent }
            .firstOrNull {
                !it.wrapsExpression() && it !is KtQualifiedExpression && it !is KtPropertyDelegate
            }
    return (site as? KtProperty)?.takeUnless { it.isLocal }
}

/** The name comes first, because it excludes almost every call without a resolution. */
private fun KtCallExpression.callsLazy(): Boolean =
    calleeExpression?.text.let { name ->
        name == LAZY.callableName.asString() || name in containingKtFile.lazyAliases()
    } && analyze(this) { resolveToCall()?.successfulFunctionCallOrNull()?.symbol?.callableId == LAZY }

private fun KtFile.lazyAliases(): List<String> =
    importDirectives.filter { it.importedFqName == LAZY.asSingleFqName() }.mapNotNull { it.aliasName }

private val LAZY = CallableId(StandardClassIds.BASE_KOTLIN_PACKAGE, Name.identifier("lazy"))

/** A function value that is an argument belongs to the declaration that its call supplies. */
private fun KtFunction.supplyingDeclaration(): ContainingDeclaration {
    val argument = generateSequence(parent) { it.parent }.firstOrNull { !it.wrapsArgument() }
    return (argument as? KtCallExpression)?.suppliedDeclaration() ?: parent.nearestDeclaration()
}

private fun PsiElement.wrapsArgument(): Boolean =
    this is KtLambdaExpression || this is KtValueArgument || this is KtValueArgumentList || wrapsExpression()

/** Parentheses, a label and an annotation do not change the value of the expression in them. */
private fun PsiElement.wrapsExpression(): Boolean =
    this is KtParenthesizedExpression || this is KtLabeledExpression || this is KtAnnotatedExpression

private fun PsiElement.lexicalDeclaration(): ContainingDeclaration {
    for ((element, part) in generateSequence(this to this) { (element, _) -> element.parent?.let { it to element } }) {
        val candidate = if (element.runsInConstruction(part, this)) null else lexicalDeclarationSite(element)
        if (candidate != null) return candidate
    }
    return ContainingDeclaration.Unsupported
}

/**
 * A stored property of an instance runs its initializer, and the expression that makes its delegate, when the instance
 * is constructed. So does a Java instance field. The accessor calls of a delegate stay with the property. The class
 * owns those calls, as it owns the calls of an `init` block. A property of a file or a named object runs at load, and
 * no declaration calls it.
 */
private fun PsiElement.runsInConstruction(part: PsiElement, call: PsiElement): Boolean =
    when (this) {
        is KtProperty -> (part === initializer || part === delegate && part !== call) && isInstanceProperty()
        is com.intellij.psi.PsiField ->
            part === initializer && !hasModifierProperty(com.intellij.psi.PsiModifier.STATIC)
        is com.intellij.psi.PsiAnonymousClass -> isBuiltFrom(part)
        else -> false
    }

private fun KtProperty.isInstanceProperty(): Boolean =
    when (val owner = containingClassOrObject) {
        null -> false
        is KtObjectDeclaration -> owner.isObjectLiteral()
        else -> true
    }

private fun lexicalDeclarationSite(element: PsiElement): ContainingDeclaration? =
    when (element) {
        is org.jetbrains.kotlin.psi.KtFunctionLiteral -> ContainingDeclaration.Deferred(element)
        is org.jetbrains.kotlin.psi.KtPropertyAccessor -> ContainingDeclaration.Found(element.property)
        is KtProperty -> if (!element.isLocal) ContainingDeclaration.Found(element) else null
        is org.jetbrains.kotlin.psi.KtParameter -> null
        // A destructured local names a value; its component call executes in the enclosing callable.
        is org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry -> null
        is org.jetbrains.kotlin.psi.KtNamedFunction -> element.callableDeclaration()
        // Object literals run their constructor and initializer path in the enclosing callable.
        // Named members are found first and retain their own lexical ownership.
        is KtObjectDeclaration -> if (!element.isObjectLiteral()) ContainingDeclaration.Found(element) else null
        is KtNamedDeclaration -> ContainingDeclaration.Found(element)
        is com.intellij.psi.PsiEnumConstantInitializer -> ContainingDeclaration.Found(element.enumConstant)
        is com.intellij.psi.PsiMember -> if (element is PsiNamedElement) ContainingDeclaration.Found(element) else null
        else -> null
    }

private fun org.jetbrains.kotlin.psi.KtNamedFunction.callableDeclaration(): ContainingDeclaration =
    if (name == null) ContainingDeclaration.Deferred(this) else ContainingDeclaration.Found(this)

/** A deferred body qualifies its lexical owner but cannot authorize an edge from that owner. */
internal fun ContainingDeclaration.Deferred.enclosingDeclaration(): ContainingDeclaration {
    var current: ContainingDeclaration = this
    while (current is ContainingDeclaration.Deferred) {
        current = current.boundary.supplyingDeclaration()
    }
    return current
}

/** A caller is a callable. Each other relation names the nearest declaration. */
internal fun PsiElement.relatedOwner(
    meaning: RelationMeaning,
    projection: IntellijK2RelationProjection,
): SupportedContainingDeclaration =
    if (meaning == RelationMeaning.Callers) nearestSupportedCallable(projection)
    else nearestSupportedDeclaration(projection)

/** Both call directions consume the same retained K2 ownership admission. */
internal fun PsiElement.nearestSupportedCallable(
    projection: IntellijK2RelationProjection
): SupportedContainingDeclaration =
    when (val owner = projection.callOwner(nearestDeclaration())) {
        is Refinement.Refined ->
            when (val projected = projection.project(owner.value.declaration)) {
                is IntellijRelationDeclarationProjection.Projected -> SupportedContainingDeclaration.Found(projected)
                IntellijRelationDeclarationProjection.Unsupported -> SupportedContainingDeclaration.Unsupported
            }
        is Refinement.Rejected ->
            when (val failure = owner.failure) {
                CallOwnershipFailure.UnsupportedBoundary -> SupportedContainingDeclaration.Unsupported
                CallOwnershipFailure.UnresolvedArgumentMapping -> SupportedContainingDeclaration.Unresolved
                is CallOwnershipFailure.ExcludedCallback -> SupportedContainingDeclaration.Excluded(failure)
            }
    }

/**
 * Proof transition: `(PsiElement, IntellijK2RelationProjection) -> SupportedContainingDeclaration`.
 *
 * A found result carries the nearest containing named declaration that has already proved it can become a detached
 * compiler-grounded relation endpoint. Unsupported local declarations are refined past instead of obscuring a supported
 * enclosing caller. Live PSI remains request-local.
 */
internal fun PsiElement.nearestSupportedDeclaration(
    projection: IntellijK2RelationProjection
): SupportedContainingDeclaration =
    supportedDeclarations(projection).firstOrNull()?.let(SupportedContainingDeclaration::Found)
        ?: SupportedContainingDeclaration.Unsupported

/**
 * Every containing named declaration, nearest first, that projects to a detached compiler-grounded endpoint. The
 * sequence is lazy: a consumer that stops at the first match projects no outer declaration.
 */
internal fun PsiElement.supportedDeclarations(
    projection: IntellijK2RelationProjection
): Sequence<IntellijRelationDeclarationProjection.Projected> =
    generateSequence(this as PsiElement?) { it.parent }
        .filterIsInstance<PsiNamedElement>()
        .filter { it is KtNamedDeclaration || it is com.intellij.psi.PsiMember }
        // A constructor parameter's type occurrence belongs to its constructor, even when
        // K2 also exposes the generated property as an independently discoverable declaration.
        .filterNot { it is org.jetbrains.kotlin.psi.KtParameter }
        .map(projection::project)
        .filterIsInstance<IntellijRelationDeclarationProjection.Projected>()

internal fun KtCallElement.calleeReferences(): KotlinCallReferences {
    if (this is KtCallExpression && callsComputedValue()) return KotlinCallReferences.ComputedValue
    val references = calleeReferenceSite()?.references?.filterIsInstance<KtReference>().orEmpty()
    return if (references.isEmpty()) {
        KotlinCallReferences.Unresolved
    } else {
        KotlinCallReferences.Found(references)
    }
}

/**
 * The callee is an expression that computes a value, as in `f(x)(y)`, `(f)(y)` and `a.f(x)(y)`. The references of that
 * expression, if it has any, name its own calls and not the function that this call runs.
 */
internal fun KtCallExpression.callsComputedValue(): Boolean = calleeExpression.let {
    it != null && it !is KtSimpleNameExpression
}

/** A supertype constructor's reference belongs to its user type, not the wrapper callee PSI. */
internal fun KtCallElement.calleeReferenceSite(): PsiElement? =
    when (val callee = calleeExpression) {
        is KtConstructorCalleeExpression -> (callee.typeReference?.typeElement as? KtUserType)?.referenceExpression
        else -> callee
    }

internal fun resumable(limitation: RelationLimitation) = IntellijRelationTermination.Resumable(setOf(limitation))

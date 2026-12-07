@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.ReferencesSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.Processor
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearch
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import io.github.amichne.kast.workspace.intellij.read.search
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.resolution.KaImplicitReceiverValue
import org.jetbrains.kotlin.analysis.api.resolution.KaSingleCall
import org.jetbrains.kotlin.analysis.api.symbols.KaClassifierSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.kdoc.psi.api.KDoc
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableDeclaration
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtFunctionType
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtNullableType
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtParameterList
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTypeArgumentList
import org.jetbrains.kotlin.psi.KtTypeProjection
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType

/**
 * Whether a value of a named object's type can exist anywhere but at a use that names the object.
 *
 * A named object has one instance, and its type has no subtype. A value of that type comes from a reference to the
 * object or from `this` inside it. Native search finds an operator call whose receiver names the object, as in
 * `Filters.ApiKey { true }`. It can miss a call on a value that reached a generic delegate or iterator first. When no
 * reference and no `this` lets the value leave a naming use, no such value exists.
 */
internal enum class ObjectValueReach {
    /** Every value of the type is the object named at a direct call, a member access, a type or an import. */
    NAMED_USES_ONLY,

    /** Some use passes the value on, or the proof ran out of budget or resolution. */
    ESCAPES,
}

/**
 * The named object that declares this member directly, without an extension receiver. A companion is left out, because
 * its class name also denotes it.
 */
internal fun KtCallableDeclaration.namedObjectOwner(): KtObjectDeclaration? {
    if (receiverTypeReference != null) return null
    val body = parent as? KtClassBody ?: return null
    val owner = body.parent as? KtObjectDeclaration ?: return null
    return owner.takeUnless { it.isCompanion() || it.isObjectLiteral() }
}

internal fun IntellijReadObservation.objectValueReach(project: Project, owner: KtObjectDeclaration): ObjectValueReach =
    if (bodyPassesItself(owner) || referencesPassValue(project, owner)) ObjectValueReach.ESCAPES
    else ObjectValueReach.NAMED_USES_ONLY

/** `this`, or an implicit receiver given to an extension, lets the object leave its own body. */
private fun IntellijReadObservation.bodyPassesItself(owner: KtObjectDeclaration): Boolean {
    if (PsiTreeUtil.findChildOfType(owner, KtThisExpression::class.java) != null) return true
    val calls = PsiTreeUtil.collectElements(owner) { it is KtCallExpression || it is KtNameReferenceExpression }
    if (calls.size > MAX_EXAMINED_ELEMENTS) return true
    return observedAnalyze(owner) {
        val self = owner.symbol
        calls.any { element ->
            ProgressManager.checkCanceled()
            when (element) {
                is KtCallExpression -> element.resolveCall()?.let { passesImplicitly(it, self) } ?: true
                is KtNameReferenceExpression -> element.resolveCall()?.let { passesImplicitly(it, self) } ?: false
                else -> true
            }
        }
    }
}

private fun KaSession.passesImplicitly(call: KaSingleCall<*, *>, self: KaSymbol): Boolean =
    (call.extensionReceiver as? KaImplicitReceiverValue)?.symbol == self

private fun IntellijReadObservation.referencesPassValue(project: Project, owner: KtObjectDeclaration): Boolean {
    var examined = 0
    var passes = false
    search(IntellijReadSearch.REFERENCES) { search ->
        ReferencesSearch.search(owner, GlobalSearchScope.projectScope(project), false)
            .forEach(
                Processor { reference ->
                    search.callbackEntered()
                    call(IntellijReadCall.REFERENCE_CALLBACK) {
                        ProgressManager.checkCanceled()
                        examined++
                        passes = examined > MAX_EXAMINED_ELEMENTS || usePasses(reference.element)
                        !passes
                    }
                }
            )
    }
    return passes
}

private fun IntellijReadObservation.usePasses(element: PsiElement): Boolean =
    when {
        element.containingFile !is KtFile -> true
        PsiTreeUtil.getParentOfType(element, KDoc::class.java, false) != null -> false
        PsiTreeUtil.getParentOfType(element, KtPackageDirective::class.java, false) != null -> false
        else ->
            PsiTreeUtil.getParentOfType(element, KtImportDirective::class.java, false)?.let { it.aliasName != null }
                ?: PsiTreeUtil.getParentOfType(element, KtUserType::class.java, false)?.let(::typePasses)
                ?: expressionPasses(element)
    }

/** A call of the object itself keeps it; so does a member access on it. Any other expression passes the value. */
private fun IntellijReadObservation.expressionPasses(element: PsiElement): Boolean {
    val name = element as? KtNameReferenceExpression ?: return true
    val call = name.parent as? KtCallExpression
    if (call != null && call.calleeExpression == name) return false
    val value: KtExpression = (name.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression == name } ?: name
    val access = value.parent as? KtQualifiedExpression ?: return true
    if (access.receiverExpression != value) return true
    return memberAccessPasses(access.selectorExpression ?: return true)
}

/**
 * A declared type of a property, a parameter or a function result names the object without producing a value. A
 * receiver type, a cast, a type test, a call's type argument and a type alias can produce one, so they pass it.
 */
private fun typePasses(type: KtUserType): Boolean {
    var element: PsiElement = type
    while (true) {
        when (val step = typeStep(element)) {
            TypeStep.Ascend -> element = element.parent
            is TypeStep.Settled -> return step.passes
        }
    }
}

private sealed interface TypeStep {
    data object Ascend : TypeStep

    data class Settled(val passes: Boolean) : TypeStep
}

/** One step from a type node toward the declaration that holds the whole type. */
private fun typeStep(element: PsiElement): TypeStep =
    when (val parent = element.parent) {
        is KtUserType,
        is KtTypeReference,
        is KtNullableType,
        is KtTypeProjection,
        is KtFunctionType -> TypeStep.Ascend
        is KtTypeArgumentList -> ascendWhen(parent.parent is KtUserType)
        is KtParameterList -> ascendWhen(parent.parent is KtFunctionType)
        is KtParameter ->
            if (parent.parent is KtParameterList && parent.parent.parent is KtFunctionType) TypeStep.Ascend
            else TypeStep.Settled(parent.typeReference != element)
        is KtProperty -> TypeStep.Settled(parent.typeReference != element)
        is KtNamedFunction -> TypeStep.Settled(parent.typeReference != element)
        else -> TypeStep.Settled(true)
    }

private fun ascendWhen(inside: Boolean): TypeStep = if (inside) TypeStep.Ascend else TypeStep.Settled(true)

/** A member keeps the object at its use; an extension receives it as a value. */
private fun IntellijReadObservation.memberAccessPasses(selector: KtExpression): Boolean =
    observedAnalyze(selector) {
        val name =
            when (selector) {
                is KtCallExpression -> selector.calleeExpression as? KtNameReferenceExpression
                is KtNameReferenceExpression -> selector
                else -> null
            } ?: return@observedAnalyze true
        if (name.mainReference.resolveToSymbol() is KaClassifierSymbol) return@observedAnalyze false
        val call: KaSingleCall<*, *> =
            when (selector) {
                is KtCallExpression -> selector.resolveCall()
                else -> name.resolveCall()
            } ?: return@observedAnalyze true
        call.extensionReceiver != null
    }

/** Above this many references or body elements the proof stops and the search stays qualified. */
private const val MAX_EXAMINED_ELEMENTS = 4096

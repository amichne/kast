@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearch
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import io.github.amichne.kast.workspace.intellij.read.search
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassLikeSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaConstructorSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbol
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtCallableReferenceExpression
import org.jetbrains.kotlin.psi.KtClassLiteralExpression
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtLabelReferenceExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtObjectDeclaration
import org.jetbrains.kotlin.psi.KtPackageDirective
import org.jetbrains.kotlin.psi.KtQualifiedExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.KtThisExpression
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.KtTypeReference
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * The calls that can call the member `invoke` of one object.
 *
 * Such a call needs a callee whose type is the object. While each source name of the object is only a callee or a
 * receiver, no variable, parameter or result has that type. Then only the callees that name the object, and the calls
 * in its own body, can call it, and no other call needs K2 work.
 */
internal sealed interface ObjectInvocations {
    /** Every call that can call `invoke` of the object, in source order. */
    data class Named(val calls: List<KtCallExpression>) : ObjectInvocations

    /** Another value can have the type of the object, so any call can call its `invoke`. */
    data object Unbounded : ObjectInvocations

    /** The read stopped before it saw each name. */
    data object Stopped : ObjectInvocations
}

/** Where a subject declares `invoke`. */
internal sealed interface InvokeOwner {
    data class Singleton(val invoked: InvokedObject) : InvokeOwner

    /** Values of many expressions can have the subject's receiver type, or source cannot name the object. */
    data object Other : InvokeOwner

    companion object {
        fun of(subject: PsiNamedElement): InvokeOwner {
            val owner = (subject as? KtNamedFunction)?.takeIf { it.receiverTypeReference == null }
            val declaration = owner?.containingClassOrObject as? KtObjectDeclaration
            val id = declaration?.getClassId()
            return if (declaration == null || id == null) Other
            else Singleton(InvokedObject(declaration, id, id.shortClassName))
        }
    }
}

/** The object that declares `invoke`, with the names that its value has in source. */
internal class InvokedObject(
    private val declaration: KtObjectDeclaration,
    private val id: ClassId,
    private val name: Name,
) {
    /** A companion is also the value of its class name. */
    private val outer: ClassId? = if (declaration.isCompanion()) id.outerClassId else null

    fun invocations(
        observation: IntellijReadObservation,
        admission: NativeRelationScopeAdmission,
    ): ObjectInvocations {
        val calls = linkedSetOf<KtCallExpression>()
        if (isNamedInJava(observation, admission)) return ObjectInvocations.Unbounded
        val bounded =
            implicitScopes(observation).all { scope ->
                readScope(scope = scope, observation = observation, admission = admission, calls = calls)
            }
        if (!bounded) return ObjectInvocations.Unbounded
        for (name in listOfNotNull(name, outer?.shortClassName)) {
            var named = true
            val query = KotlinNameSearch(name = name, scope = GlobalSearchScope.projectScope(declaration.project))
            val exhausted =
                observation.forEachKotlinName(declaration.project, query, admission) { site ->
                    named = observation.observedAnalyze(site) { nameKeepsValue(site, calls) }
                    named
                }
            if (!named) return ObjectInvocations.Unbounded
            if (!exhausted) return ObjectInvocations.Stopped
        }
        return ObjectInvocations.Named(
            calls.sortedWith(compareBy({ it.containingFile.virtualFile?.path.orEmpty() }, { it.textOffset }))
        )
    }

    /** Java reads the object as a field, and K2 gives that value to Kotlin. */
    private fun isNamedInJava(
        observation: IntellijReadObservation,
        admission: NativeRelationScopeAdmission,
    ): Boolean {
        val project = declaration.project
        val java =
            GlobalSearchScope.getScopeRestrictedByFileTypes(
                GlobalSearchScope.projectScope(project),
                JavaFileType.INSTANCE,
            )
        return !observation.search(IntellijReadSearch.SCOPED_FILES) { search ->
            PsiSearchHelper.getInstance(project).processCandidateFilesForText(
                java,
                UsageSearchContext.IN_CODE,
                true,
                name.asString(),
            ) {
                search.callbackEntered()
                admission.check()
                false
            }
        }
    }

    /**
     * The declarations whose code can have the object as an implicit receiver: its own, and for a companion also the
     * class around it and each subclass of that class.
     */
    private fun implicitScopes(observation: IntellijReadObservation): Set<PsiElement> {
        val scopes = linkedSetOf<PsiElement>(declaration)
        val around = declaration.containingClassOrObject
        if (outer == null || around == null) return scopes
        scopes += around
        observation.forEachSubtype(around, GlobalSearchScope.projectScope(around.project)) { subtype ->
            scopes += subtype.navigationElement
        }
        return scopes
    }

    /** In [scope], `this` can be the object, and a name without a receiver can take the object as one. */
    private fun readScope(
        scope: PsiElement,
        observation: IntellijReadObservation,
        admission: NativeRelationScopeAdmission,
        calls: MutableSet<KtCallExpression>,
    ): Boolean =
        PsiTreeUtil.processElements(scope) { element ->
            ProgressManager.checkCanceled()
            admission.check()
            when (element) {
                is KtThisExpression ->
                    observation.observedAnalyze(element) { !hasObjectType(element) || valueIsUsedHere(element, calls) }
                is KtCallExpression -> {
                    calls += element
                    true
                }
                is KtNameReferenceExpression ->
                    element.hasReceiver() || observation.observedAnalyze(element) { keepsImplicitReceiver(element) }
                else -> true
            }
        }

    /** Whether [site] names another declaration, or names the object and gives its value to nothing. */
    private fun KaSession.nameKeepsValue(
        site: KtSimpleNameExpression,
        calls: MutableSet<KtCallExpression>,
    ): Boolean {
        val directive = site.getStrictParentOfType<KtImportDirective>()
        if (directive != null) return directive.aliasName == null || symbols(site).none(::isObjectOrOuter)
        if (site.getStrictParentOfType<KtPackageDirective>() != null) return true
        // `this@Name` is in the body of `Name`, which [readScope] reads.
        if (site is KtLabelReferenceExpression) return true
        val call = site.parent as? KtCallExpression
        if (call?.calleeExpression === site) {
            calls += call
            return !hasObjectType(call)
        }
        val symbols = symbols(site)
        return when {
            symbols.isEmpty() -> false
            symbols.none(::isObjectOrOuter) -> true
            site.parent is KtUserType -> isOtherType(site, symbols)
            else -> valueIsUsedHere(site.qualified(), calls)
        }
    }

    /** A type name gives the object's type to a value, but the name of the outer class does so only as an alias. */
    private fun isOtherType(site: KtSimpleNameExpression, symbols: Collection<KaSymbol>): Boolean =
        site.parent.parent is KtUserType ||
            symbols.none(::isObject) &&
                generateSequence(site.getStrictParentOfType<KtTypeReference>()) { it.getStrictParentOfType() }
                    .none { it.parent is KtTypeAlias }

    /** [value] is a callee or a receiver, and the expression around it does not give the object to anything else. */
    private fun KaSession.valueIsUsedHere(value: KtExpression, calls: MutableSet<KtCallExpression>): Boolean =
        when (val user = value.parent) {
            is KtCallExpression -> {
                calls += user
                user.calleeExpression === value && !hasObjectType(user)
            }
            is KtQualifiedExpression ->
                user.receiverExpression === value && user.selectorExpression?.let { selects(user, it) } == true
            is KtCallableReferenceExpression ->
                user.receiverExpression === value && symbols(user.callableReference).keepReceiver()
            is KtClassLiteralExpression -> value is KtNameReferenceExpression && symbols(value).none(::isObject)
            else -> false
        }

    /** A nested class, or a member whose result is another value. A generic extension can return its receiver. */
    private fun KaSession.selects(access: KtQualifiedExpression, selector: KtExpression): Boolean {
        val name = (selector as? KtCallExpression)?.calleeExpression ?: selector
        val selected = (name as? KtSimpleNameExpression)?.let { symbols(it) }.orEmpty()
        return selected.keepReceiver() && (selected.all { it is KaClassLikeSymbol } || !hasObjectType(access))
    }

    /** Whether each selected declaration is known, and none can give its receiver to anything else. */
    private fun Collection<KaSymbol>.keepReceiver(): Boolean =
        isNotEmpty() && all { it is KaClassLikeSymbol || it is KaCallableSymbol && !isGenericExtension(it) }

    /** A generic function or property can give its receiver, or a context argument, to a lambda or a result. */
    private fun KaSession.keepsImplicitReceiver(name: KtNameReferenceExpression): Boolean =
        symbols(name).none { it is KaCallableSymbol && isGenericExtension(it) }

    private fun isGenericExtension(symbol: KaCallableSymbol): Boolean =
        symbol.typeParameters.isNotEmpty() && (symbol.receiverParameter != null || symbol.contextReceivers.isNotEmpty())

    private fun KaSession.hasObjectType(expression: KtExpression): Boolean =
        (expression.expressionType as? KaClassType)?.classId == id

    private fun KaSession.symbols(site: KtSimpleNameExpression): Collection<KaSymbol> =
        site.mainReference.resolveToSymbols()

    private fun isObject(symbol: KaSymbol): Boolean = (symbol as? KaClassLikeSymbol)?.classId == id

    private fun isObjectOrOuter(symbol: KaSymbol): Boolean =
        when (symbol) {
            is KaClassLikeSymbol -> symbol.classId == id || symbol.classId == outer
            is KaConstructorSymbol -> symbol.containingClassId == outer
            else -> false
        }
}

private fun KtNameReferenceExpression.hasReceiver(): Boolean {
    val used = (parent as? KtCallExpression)?.takeIf { it.calleeExpression === this } ?: this
    return (used.parent as? KtQualifiedExpression)?.selectorExpression === used
}

/** `a.b.Name` for `Name`. */
private fun KtExpression.qualified(): KtExpression =
    generateSequence<KtExpression>(this) { value ->
            (value.parent as? KtQualifiedExpression)?.takeIf { it.selectorExpression === value }
        }
        .last()

/** The search for the calls of an object's `invoke`. It reads [everywhere] when another value can be the object. */
internal class ObjectInvocationSearch(
    private val invoked: InvokedObject,
    private val everywhere: ConventionSiteSearch.Inventory,
) : ConventionSiteSearch by everywhere {
    override fun forEachSite(
        admission: NativeRelationScopeAdmission,
        collector: IntellijRelationCollector,
        observation: IntellijReadObservation,
        process: (PsiReference) -> Boolean,
    ): Boolean {
        val found =
            try {
                invoked.invocations(observation, admission)
            } catch (_: NativeRelationScopeStopped) {
                ObjectInvocations.Stopped
            }
        return when (found) {
            ObjectInvocations.Stopped -> false
            ObjectInvocations.Unbounded -> everywhere.forEachSite(admission, collector, observation, process)
            is ObjectInvocations.Named -> everywhere.offer(found.calls, collector, process)
        }
    }
}

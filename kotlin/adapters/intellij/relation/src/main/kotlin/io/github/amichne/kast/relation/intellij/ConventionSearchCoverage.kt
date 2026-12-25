@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.ide.highlighter.JavaFileType
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.PsiSearchHelper
import com.intellij.psi.search.UsageSearchContext
import io.github.amichne.kast.relation.contract.ConventionSearchGap
import io.github.amichne.kast.relation.contract.ConventionTypeLinkRole
import io.github.amichne.kast.relation.contract.RelationOmissionSample
import io.github.amichne.kast.relation.contract.UnsearchableConventionRole
import io.github.amichne.kast.symbol.contract.isKotlinConventionName
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.stubindex.KotlinFunctionShortNameIndex
import org.jetbrains.kotlin.name.ClassId
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtPrimaryConstructor
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * How a read proves that no convention use of one subject remains. Native reference search proves it only where its
 * providers reach every use. Where they do not, Kast's own inventory of the subject's call syntax proves it instead.
 */
internal sealed interface ConventionSearchCoverage {
    /** Exhausted native reference search holds every convention use. */
    data object Exhaustive : ConventionSearchCoverage

    /**
     * Native search can miss a use, so the read also enumerates every element of [syntax] in the searched modules that
     * can see the subject. That inventory is exhaustive by construction, so it needs no rule about how native search
     * follows types.
     */
    data class Inventoried(val syntax: ConventionSiteSyntax) : ConventionSearchCoverage

    /**
     * Native search misses uses through [gap], and no inventory replaces it. The inventory confirms sites of a source
     * subject only, so a compiled declaration keeps its gap.
     */
    data class Incomplete(val gap: ConventionSearchGap) : ConventionSearchCoverage
}

/**
 * Native search has no provider for loop steps or for the indexed write in a compound assignment, and it misses
 * delegate accessors behind `provideDelegate`. For other operators it follows inferred types, and that route stops at
 * values from a source-declared iterator or delegate. Such a link matters only when the link can produce the subject's
 * receiver type, and only when it lies in the scope that [links] computes on demand. Where native search can miss a
 * use, the subject's call syntax is inventoried. The reference inventory enumerates the Kotlin property uses of a Java
 * accessor itself, so property syntax needs no inventory here.
 */
internal fun IntellijK2RelationProjection.conventionSearchCoverage(
    project: Project,
    subject: PsiNamedElement,
    links: () -> GlobalSearchScope,
): ConventionSearchCoverage =
    when (val declared = declaredCoverage(project, subject, links)) {
        is ConventionSearchCoverage.Inventoried,
        is ConventionSearchCoverage.Incomplete -> declared
        ConventionSearchCoverage.Exhaustive ->
            when (val syntax = subject.conventionSyntax()) {
                null -> declared
                else ->
                    if (hasGeneratedJavaMembers(project, links())) ConventionSearchCoverage.Inventoried(syntax)
                    else declared
            }
    }

/**
 * Lombok adds accessors to a Java class without a declaration in any file. The Kotlin compiler types a value that comes
 * from such an accessor, but native search has no declaration to follow to it.
 */
private fun hasGeneratedJavaMembers(project: Project, scope: GlobalSearchScope): Boolean =
    !PsiSearchHelper.getInstance(project)
        .processCandidateFilesForText(
            GlobalSearchScope.getScopeRestrictedByFileTypes(scope, JavaFileType.INSTANCE),
            UsageSearchContext.IN_CODE,
            true,
            LOMBOK_PACKAGE,
        ) {
            false
        }

private const val LOMBOK_PACKAGE = "lombok"

private fun IntellijK2RelationProjection.declaredCoverage(
    project: Project,
    subject: PsiNamedElement,
    links: () -> GlobalSearchScope,
): ConventionSearchCoverage =
    when (subject) {
        is PsiMethod -> javaMethodCoverage(subject)
        is KtNamedFunction ->
            if (isConventionSubject(subject)) functionCoverage(project, subject, links)
            else ConventionSearchCoverage.Exhaustive
        // A data class property is also the target of its generated component function.
        is KtParameter ->
            if (subject.isDataComponent())
                covered(
                    brokenTypeLink(project, links(), dataReceiver(subject)),
                    subject.componentPosition()?.let(ConventionSiteSyntax::Destructuring),
                )
            else ConventionSearchCoverage.Exhaustive
        // Decompiled source lists that property in the class body, and native search misses its destructuring.
        is KtProperty ->
            if (subject.isBinaryDeclaration() && subject.isDataProperty()) COMPILED_DECLARATION
            else ConventionSearchCoverage.Exhaustive
        else -> ConventionSearchCoverage.Exhaustive
    }

/** Whether native reference search alone can reach every convention use of a source subject. */
private sealed interface NativeSearchReach {
    data object Exhaustive : NativeSearchReach

    /** [gap] names the first rule that leaves native search short of every use. */
    data class Misses(val gap: ConventionSearchGap) : NativeSearchReach
}

/** A use that native search can miss enters the read through the inventory of [syntax], when the name has one. */
private fun covered(native: NativeSearchReach, syntax: ConventionSiteSyntax?): ConventionSearchCoverage =
    when (native) {
        NativeSearchReach.Exhaustive -> ConventionSearchCoverage.Exhaustive
        is NativeSearchReach.Misses ->
            syntax?.let(ConventionSearchCoverage::Inventoried) ?: ConventionSearchCoverage.Incomplete(native.gap)
    }

internal fun KtParameter.componentPosition(): Int? =
    (ownerFunction as? KtPrimaryConstructor)?.valueParameters?.indexOf(this)?.takeIf { it >= 0 }

/**
 * Kotlin accepts a matching Java method as an operator without a modifier. Native search misses the operator uses of a
 * compiled one, as it does for a compiled Kotlin operator.
 */
private fun javaMethodCoverage(method: PsiMethod): ConventionSearchCoverage =
    when (val role = UNSEARCHABLE_CONVENTIONS[method.name]) {
        null ->
            if (method.isBinaryDeclaration() && isKotlinConventionName(method.name)) COMPILED_DECLARATION
            else ConventionSearchCoverage.Exhaustive
        is UnsearchableConventionRole ->
            if (method.isBinaryDeclaration()) COMPILED_DECLARATION
            else
                covered(
                    NativeSearchReach.Misses(ConventionSearchGap.NoProvider(role)),
                    ConventionSiteSyntax.forFunction(method.name),
                )
    }

/** A compiled operator, a role without a provider, or a reachable type link, checked in that order. */
private fun IntellijK2RelationProjection.functionCoverage(
    project: Project,
    function: KtNamedFunction,
    links: () -> GlobalSearchScope,
): ConventionSearchCoverage {
    if (function.isBinaryDeclaration()) return COMPILED_DECLARATION
    val native =
        when (val role = UNSEARCHABLE_CONVENTIONS[function.name]) {
            null ->
                when (val link = brokenTypeLink(project, links(), functionReceiver(function))) {
                    NativeSearchReach.Exhaustive -> link
                    is NativeSearchReach.Misses ->
                        if (onlyNamedObjectValues(project, function)) NativeSearchReach.Exhaustive else link
                }
            is UnsearchableConventionRole -> NativeSearchReach.Misses(ConventionSearchGap.NoProvider(role))
        }
    return covered(native, function.name?.let(ConventionSiteSyntax::forFunction))
}

private val COMPILED_DECLARATION = ConventionSearchCoverage.Incomplete(ConventionSearchGap.CompiledDeclaration)

/** The receiver identity limits which links matter. An unavailable identity leaves every link possible. */
private sealed interface ConventionReceiver {
    data class Known(val own: ClassId, val supertypes: Set<ClassId>) : ConventionReceiver

    data object Unavailable : ConventionReceiver
}

/** Classes that a link's declared type names, and the supertypes that those classes also satisfy. */
private sealed interface ProducedClasses {
    data class Known(val named: Set<ClassId>, val satisfied: Set<ClassId>) : ProducedClasses

    /** A type variable or error type excludes no receiver. */
    data object Unbounded : ProducedClasses
}

/**
 * A broken type link matters only to a value that reached it. A named object's value cannot when every use names it, as
 * in `Filters.ApiKey { true }`, so native search already holds every operator call on it.
 */
private fun IntellijK2RelationProjection.onlyNamedObjectValues(project: Project, function: KtNamedFunction): Boolean {
    val owner = function.namedObjectOwner() ?: return false
    return observation.objectValueReach(project, owner) == ObjectValueReach.NAMED_USES_ONLY
}

private fun IntellijK2RelationProjection.isConventionSubject(function: KtNamedFunction): Boolean =
    observation.observedAnalyze(function) {
        when (val symbol = function.symbol) {
            is KaNamedFunctionSymbol -> isConvention(symbol)
            else -> false
        }
    }

internal fun KtParameter.isDataComponent(): Boolean =
    hasValOrVar() &&
        ((ownerFunction as? KtPrimaryConstructor)?.getContainingClassOrObject() as? KtClass)?.isData() == true

private fun KtProperty.isDataProperty(): Boolean {
    val owner = containingClassOrObject as? KtClass ?: return false
    return owner.isData() && owner.primaryConstructorParameters.any { it.name == name }
}

private fun IntellijK2RelationProjection.functionReceiver(function: KtNamedFunction): ConventionReceiver =
    observation.observedAnalyze(function) {
        val symbol = function.symbol as? KaNamedFunctionSymbol
        receiver(symbol?.receiverParameter?.returnType ?: (symbol?.containingSymbol as? KaClassSymbol)?.defaultType)
    }

private fun IntellijK2RelationProjection.dataReceiver(parameter: KtParameter): ConventionReceiver {
    val owner =
        (parameter.ownerFunction as? KtPrimaryConstructor)?.getContainingClassOrObject()
            ?: return ConventionReceiver.Unavailable
    return observation.observedAnalyze(owner) { receiver((owner.symbol as? KaClassSymbol)?.defaultType) }
}

private fun KaSession.receiver(type: KaType?): ConventionReceiver {
    val own = (type as? KaClassType)?.classId?.takeUnless { it.isLocal } ?: return ConventionReceiver.Unavailable
    return ConventionReceiver.Known(own, type.allSupertypes.mapNotNull { (it as? KaClassType)?.classId }.toSet())
}

/** The first source link, in [TYPE_LINKS] order, whose value can reach a call on [receiver]. */
private fun IntellijK2RelationProjection.brokenTypeLink(
    project: Project,
    scope: GlobalSearchScope,
    receiver: ConventionReceiver,
): NativeSearchReach {
    for ((name, role) in TYPE_LINKS) {
        val links = mutableListOf<KtNamedFunction>()
        KotlinFunctionShortNameIndex.processElements(name, project, scope) { links.add(it) }
        for (link in links) {
            if (observation.canProduce(link, receiver))
                return NativeSearchReach.Misses(ConventionSearchGap.TypeLink(role, linkLocation(link)))
        }
    }
    return NativeSearchReach.Exhaustive
}

/** The link's name locates it; a declaration without one is located by its whole text. */
private fun IntellijK2RelationProjection.linkLocation(link: KtNamedFunction): RelationOmissionSample {
    val anchor: PsiElement = link.nameIdentifier ?: link
    return omissionSample(anchor, TextRange(0, anchor.textLength))
}

private fun IntellijReadObservation.canProduce(link: KtNamedFunction, receiver: ConventionReceiver): Boolean =
    observedAnalyze(link) {
        val function = link.symbol as? KaNamedFunctionSymbol ?: return@observedAnalyze true
        if (!isConvention(function) || isFollowedOverride(function)) return@observedAnalyze false
        when (receiver) {
            ConventionReceiver.Unavailable -> true
            is ConventionReceiver.Known ->
                when (val produced = producedClasses(function.returnType)) {
                    ProducedClasses.Unbounded -> true
                    is ProducedClasses.Known ->
                        receiver.own in produced.satisfied || produced.named.any { it in receiver.supertypes }
                }
        }
    }

private fun KaSession.isConvention(function: KaNamedFunctionSymbol): Boolean =
    function.isOperator || function.allOverriddenSymbols.any { (it as? KaNamedFunctionSymbol)?.isOperator == true }

/** Native search follows loops over platform iterables. It does not follow a delegate accessor override. */
private fun KaSession.isFollowedOverride(function: KaNamedFunctionSymbol): Boolean =
    function.name.asString() != ConventionCallRole.GET_VALUE.functionName &&
        function.allOverriddenSymbols.any {
            it.origin == KaSymbolOrigin.LIBRARY || it.origin == KaSymbolOrigin.JAVA_LIBRARY
        }

private fun KaSession.producedClasses(type: KaType): ProducedClasses {
    val named = mutableSetOf<ClassId>()
    val satisfied = mutableSetOf<ClassId>()
    val pending = ArrayDeque(listOf(type))
    while (pending.isNotEmpty()) {
        val current = pending.removeFirst() as? KaClassType ?: return ProducedClasses.Unbounded
        if (!named.add(current.classId)) continue
        val supertypes = current.allSupertypes.toList()
        satisfied += current.classId
        satisfied += supertypes.mapNotNull { (it as? KaClassType)?.classId }
        pending += current.typeArguments.mapNotNull { it.type }
        // A step type such as `Steps : Iterator<Money>` produces the argument of its supertype.
        pending += supertypes.flatMap { (it as? KaClassType)?.typeArguments.orEmpty() }.mapNotNull { it.type }
    }
    return ProducedClasses.Known(named, satisfied)
}

/** Function names that native search has no provider for, with the role that each one calls. */
private val UNSEARCHABLE_CONVENTIONS: Map<String, UnsearchableConventionRole> =
    UnsearchableConventionRole.entries
        .mapNotNull { role -> role.callRole().functionName?.let { name -> name to role } }
        .toMap()

private fun UnsearchableConventionRole.callRole(): ConventionCallRole =
    when (this) {
        UnsearchableConventionRole.SET -> ConventionCallRole.SET
        UnsearchableConventionRole.HAS_NEXT -> ConventionCallRole.HAS_NEXT
        UnsearchableConventionRole.NEXT -> ConventionCallRole.NEXT
        UnsearchableConventionRole.GET_VALUE -> ConventionCallRole.GET_VALUE
        UnsearchableConventionRole.SET_VALUE -> ConventionCallRole.SET_VALUE
    }

/** Function names whose result native search does not follow, in the order that links are examined. */
private val TYPE_LINKS: List<Pair<String, ConventionTypeLinkRole>> =
    ConventionTypeLinkRole.entries.mapNotNull { role -> role.callRole().functionName?.let { name -> name to role } }

private fun ConventionTypeLinkRole.callRole(): ConventionCallRole =
    when (this) {
        ConventionTypeLinkRole.ITERATOR -> ConventionCallRole.ITERATOR
        ConventionTypeLinkRole.NEXT -> ConventionCallRole.NEXT
        ConventionTypeLinkRole.GET_VALUE -> ConventionCallRole.GET_VALUE
    }

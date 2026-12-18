@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.module.Module
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.module.ModuleUtilCore
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.relation.contract.ConventionSearchGap
import io.github.amichne.kast.relation.contract.ConventionTypeLinkRole
import io.github.amichne.kast.relation.contract.RelationOmissionSample
import io.github.amichne.kast.relation.contract.UnsearchableConventionRole
import io.github.amichne.kast.symbol.contract.isKotlinConventionName
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.containingSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaNamedFunctionSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaSymbolOrigin
import org.jetbrains.kotlin.analysis.api.types.KaClassType
import org.jetbrains.kotlin.analysis.api.types.KaType
import org.jetbrains.kotlin.idea.facet.KotlinFacet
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

private fun KtParameter.componentPosition(): Int? =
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

/**
 * Where a link can qualify a search over [searched] for calls of [subject]. Native search loses a type only where it is
 * inferred through a link. A value reaches a call site only from the site's module or a module that it depends on,
 * directly or not, and only a module that reaches the subject's module can call it. So only links in the dependency
 * closures of those searched modules matter. An owner or module name that does not name exactly one live module leaves
 * every project link possible.
 */
internal fun IntellijReadObservation.conventionLinkScope(
    project: Project,
    subject: PsiElement,
    searched: CompiledRelationScope,
): GlobalSearchScope =
    when (val callers = subjectCallers(project, subject, searched)) {
        SubjectCallers.Unknown -> GlobalSearchScope.projectScope(project)
        is SubjectCallers.Known -> union(callers.closures.values.flatten().toSet())
    }

/**
 * Where a call of [subject] can be in a search over [searched]: in a searched module that sees the subject's module.
 * Without a known module graph, every searched file stays possible.
 */
internal fun IntellijReadObservation.conventionSiteScope(
    project: Project,
    subject: PsiElement,
    searched: CompiledRelationScope,
): GlobalSearchScope =
    when (val callers = subjectCallers(project, subject, searched)) {
        SubjectCallers.Unknown -> searched.nativeScope
        is SubjectCallers.Known -> searched.nativeScope.intersectWith(union(callers.closures.keys))
    }

private fun union(modules: Set<Module>): GlobalSearchScope =
    // No searched module can call the subject, so no searched call site exists and no link can matter.
    if (modules.isEmpty()) GlobalSearchScope.EMPTY_SCOPE
    else GlobalSearchScope.union(modules.map(GlobalSearchScope::moduleScope))

/** The searched modules that can call one subject. */
private sealed interface SubjectCallers {
    /** Each searched module that sees the subject's module, with every module that it sees. */
    data class Known(val closures: Map<Module, Set<Module>>) : SubjectCallers

    /** The subject's module, or a module name on the way, does not name exactly one live module. */
    data object Unknown : SubjectCallers
}

private fun IntellijReadObservation.subjectCallers(
    project: Project,
    subject: PsiElement,
    searched: CompiledRelationScope,
): SubjectCallers {
    val owner = call(IntellijReadCall.MODULE_FOR_ELEMENT) { ModuleUtilCore.findModuleForPsiElement(subject) }
    if (owner == null || owner.isDisposed) return SubjectCallers.Unknown
    val graph = ModuleVisibility(this, project)
    val callers = linkedMapOf<Module, Set<Module>>()
    for (name in searched.sourceRoots.mapTo(linkedSetOf()) { it.module.value }) {
        when (val closure = graph.closure(name)) {
            ModuleClosure.Unmatched -> return SubjectCallers.Unknown
            is ModuleClosure.Known -> if (owner in closure.modules) callers[closure.start] = closure.modules
        }
    }
    return SubjectCallers.Known(callers)
}

/** One module and every module that it sees, directly or not. */
private sealed interface ModuleClosure {
    /** [modules] holds [start] itself. */
    data class Known(val start: Module, val modules: Set<Module>) : ModuleClosure

    /** A module name on the way does not name exactly one live module. */
    data object Unmatched : ModuleClosure
}

/** Live modules by name and the modules that each one sees. Every read of one request goes through one instance. */
private class ModuleVisibility(private val observation: IntellijReadObservation, project: Project) {
    private val byName =
        observation
            .call(IntellijReadCall.MODULE_INVENTORY) { ModuleManager.getInstance(project).modules }
            .groupBy(Module::getName)
    private val visible = mutableMapOf<Module, ModuleClosure>()

    fun closure(name: String): ModuleClosure {
        val start = live(name) ?: return ModuleClosure.Unmatched
        val reached = linkedSetOf<Module>()
        val pending = ArrayDeque(listOf(start))
        while (pending.isNotEmpty()) {
            val module = pending.removeFirst()
            if (!reached.add(module)) continue
            when (val direct = visible.getOrPut(module) { direct(module) }) {
                ModuleClosure.Unmatched -> return direct
                is ModuleClosure.Known -> pending += direct.modules
            }
        }
        return ModuleClosure.Known(start, reached)
    }

    private fun live(name: String): Module? = byName[name]?.singleOrNull()?.takeUnless(Module::isDisposed)

    private fun direct(module: Module): ModuleClosure {
        val entries =
            observation.call(IntellijReadCall.MODULE_DEPENDENCIES) {
                ModuleRootManager.getInstance(module).getDependencies(true).toSet()
            }
        // A Kotlin facet can make more modules visible than the order entries name.
        val settings =
            observation.call(IntellijReadCall.KOTLIN_FACET) { KotlinFacet.get(module) }?.configuration?.settings
        val named = settings?.let {
            it.additionalVisibleModuleNames + it.dependsOnModuleNames + it.implementedModuleNames
        }
        val facets = named.orEmpty().map { live(it) ?: return ModuleClosure.Unmatched }
        return ModuleClosure.Known(module, entries + facets)
    }
}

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

private fun KtParameter.isDataComponent(): Boolean =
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

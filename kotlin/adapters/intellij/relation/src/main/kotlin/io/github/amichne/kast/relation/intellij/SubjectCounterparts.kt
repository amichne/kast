@file:OptIn(
    org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class,
    org.jetbrains.kotlin.analysis.api.KaIdeApi::class,
)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiClass
import com.intellij.psi.PsiMember
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.search.GlobalSearchScope
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationConfirmedReferenceTarget
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationReferenceTargetFailure
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.projectStructure.kaModule
import org.jetbrains.kotlin.analysis.api.symbols.KaCallableSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaClassSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaDeclarationSymbol
import org.jetbrains.kotlin.analysis.api.symbols.KaTypeAliasSymbol
import org.jetbrains.kotlin.idea.stubindex.KotlinClassShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinFunctionShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinPropertyShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasByExpansionShortNameIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasShortNameIndex
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtDeclaration
import org.jetbrains.kotlin.psi.KtEnumEntry
import org.jetbrains.kotlin.psi.KtNamedDeclaration
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParameter
import org.jetbrains.kotlin.psi.KtProperty
import org.jetbrains.kotlin.psi.KtTypeAlias
import org.jetbrains.kotlin.psi.psiUtil.containingClassOrObject

/**
 * The other declarations of a multiplatform subject. A call that the compiler binds to an `expect` declaration runs the
 * `actual` one of the target platform, so a use of either is a use of both.
 */
internal sealed interface SubjectCounterparts {
    /** Each declaration that a use of the subject can name. */
    val declarations: List<PsiNamedElement>

    /** The class that a typealias stands for. The constructors and the subclasses of that class are its own too. */
    val classes: List<PsiNamedElement>

    /** Each declaration whose rows are rows of the subject. */
    val searched: List<PsiNamedElement>
        get() = declarations + classes

    /** The subject has one declaration. */
    data object None : SubjectCounterparts {
        override val declarations: List<PsiNamedElement> = emptyList()
        override val classes: List<PsiNamedElement> = emptyList()
    }

    /**
     * The subject is `actual`. [declarations] holds each `expect` that the compiler matches it with, and [siblings] the
     * `actual` declarations of the other platforms.
     */
    data class Expects(
        override val declarations: List<PsiNamedElement>,
        val siblings: List<PsiNamedElement>,
        override val classes: List<PsiNamedElement> = emptyList(),
    ) : SubjectCounterparts

    /** The subject is `expect`. [declarations] holds each `actual` that the compiler matches with it. */
    data class Actuals(
        override val declarations: List<PsiNamedElement>,
        override val classes: List<PsiNamedElement>,
    ) : SubjectCounterparts

    companion object {
        fun of(plan: IntellijRelationPlan, observation: IntellijReadObservation): SubjectCounterparts =
            when (plan) {
                is IntellijRelationPlan.References ->
                    of(
                        plan.subject,
                        observation,
                        throughClass =
                            when (plan.confirmation) {
                                // A name of a class is not a name of its typealias.
                                is IntellijReferenceConfirmationPlan.ExactSymbol -> false
                                IntellijReferenceConfirmationPlan.ClassConstruction -> true
                            },
                    )
                is IntellijRelationPlan.Definitions ->
                    when (val subject = plan.subject) {
                        is KtTypeAlias -> ofAlias(subject, observation)
                        else -> of(subject, observation, throughClass = true)
                    }
                is IntellijRelationPlan.Callees,
                is IntellijRelationPlan.Supers -> None
            }

        /** The declarations below a typealias are the declarations below its class. */
        private fun ofAlias(alias: KtTypeAlias, observation: IntellijReadObservation): SubjectCounterparts =
            when (val aliased = CounterpartReader(observation).aliasedClass(alias)) {
                null -> None
                else ->
                    when (val found = of(aliased, observation, throughClass = true)) {
                        None -> Expects(emptyList(), emptyList(), classes = listOf(aliased))
                        is Expects -> found.copy(classes = found.classes + aliased)
                        is Actuals -> found.copy(classes = found.classes + aliased)
                    }
            }

        private fun of(
            subject: PsiNamedElement,
            observation: IntellijReadObservation,
            throughClass: Boolean,
        ): SubjectCounterparts {
            val reader = CounterpartReader(observation)
            val found =
                when ((subject as? KtNamedDeclaration)?.platformRole() ?: PlatformRole.COMMON) {
                    PlatformRole.COMMON -> reader.expected(subject, reader.expectsThroughAliases(subject, throughClass))
                    PlatformRole.EXPECT -> {
                        val actuals = reader.actuals(subject as KtNamedDeclaration)
                        Actuals(
                            declarations = actuals,
                            classes = if (throughClass) reader.aliasedClasses(actuals) else emptyList(),
                        )
                    }
                    PlatformRole.ACTUAL -> reader.expected(subject, reader.expects(subject as KtNamedDeclaration))
                }
            return if (found.declarations.isEmpty()) None else found
        }
    }
}

/** Which other declarations stand for one subject when the compiler names the target of a reference. */
internal sealed interface TargetCounterparts {
    fun evidence(target: PsiNamedElement): CompilerGroundedSymbolEvidence?

    data object None : TargetCounterparts {
        override fun evidence(target: PsiNamedElement): CompilerGroundedSymbolEvidence? = null
    }

    /** A reference to one of [declarations] is a reference to the subject that [subject] identifies. */
    class Of(
        private val declarations: Set<PsiNamedElement>,
        private val subject: CompilerGroundedSymbolEvidence,
    ) : TargetCounterparts {
        override fun evidence(target: PsiNamedElement): CompilerGroundedSymbolEvidence? = subject.takeIf {
            target in declarations
        }
    }
}

/** Proves that a reference to [target] is a reference to [subject], directly or through a counterpart. */
internal fun TargetCounterparts.confirm(
    subject: RelationEndpoint,
    target: PsiNamedElement,
    evidence: CompilerGroundedSymbolEvidence,
): Refinement<RelationConfirmedReferenceTarget, RelationReferenceTargetFailure> =
    when (val direct = RelationConfirmedReferenceTarget.fromCompiler(subject, evidence)) {
        is Refinement.Refined -> direct
        is Refinement.Rejected ->
            when (val shared = evidence(target)) {
                null -> direct
                else -> RelationConfirmedReferenceTarget.fromCompiler(subject, shared)
            }
    }

/** Confirms one definition edge from [subject], directly or through a counterpart. */
internal fun IntellijK2RelationProjection.confirmDefinition(
    subject: PsiNamedElement,
    counterparts: SubjectCounterparts,
    declaration: PsiNamedElement,
    relation: IntellijDefinitionRelation,
): IntellijK2DefinitionConfirmation {
    when (counterparts) {
        SubjectCounterparts.None -> Unit
        is SubjectCounterparts.Actuals ->
            if (relation.includesActuals() && declaration in counterparts.declarations)
                return IntellijK2DefinitionConfirmation.CONFIRMED
        is SubjectCounterparts.Expects ->
            if (
                // Another `actual` of one `expect` is not below the subject.
                declaration == subject ||
                    declaration in counterparts.siblings ||
                    isOnOtherPlatform(subject, declaration, counterparts)
            )
                return IntellijK2DefinitionConfirmation.DIFFERENT_RELATION
    }
    val confirmations = (listOf(subject) + counterparts.searched).map { confirmDefinition(it, declaration, relation) }
    return confirmations.firstOrNull { it == IntellijK2DefinitionConfirmation.CONFIRMED } ?: confirmations.first()
}

/** A declaration that sees the `actual` of another platform, and not the subject, never runs with the subject. */
private fun IntellijK2RelationProjection.isOnOtherPlatform(
    subject: PsiNamedElement,
    declaration: PsiNamedElement,
    expects: SubjectCounterparts.Expects,
): Boolean =
    observation.observedAnalyze(declaration.kaModule(null)) {
        !subject.canBeAnalysed() && expects.siblings.any { it.canBeAnalysed() }
    }

private enum class PlatformRole {
    COMMON,
    EXPECT,
    ACTUAL,
}

/** A member of an `expect` or `actual` class has the role of its class. The compiler confirms each match. */
private fun KtDeclaration.platformRole(): PlatformRole =
    generateSequence(this) { it.owningClass() }
        .firstNotNullOfOrNull { declaration ->
            when {
                declaration.hasModifier(KtTokens.EXPECT_KEYWORD) -> PlatformRole.EXPECT
                declaration.hasModifier(KtTokens.ACTUAL_KEYWORD) -> PlatformRole.ACTUAL
                else -> null
            }
        } ?: PlatformRole.COMMON

private fun KtDeclaration.owningClass(): KtClassOrObject? =
    if (this is KtParameter) (ownerFunction as? KtConstructor<*>)?.getContainingClassOrObject()
    else containingClassOrObject

private class CounterpartReader(private val observation: IntellijReadObservation) {
    fun expected(subject: PsiNamedElement, expects: List<PsiNamedElement>): SubjectCounterparts =
        SubjectCounterparts.Expects(
            expects,
            expects.filterIsInstance<KtNamedDeclaration>().flatMap(::actuals).filter { it != subject },
        )

    /**
     * The compiler also matches an override with a member that the `expect` class only inherits, such as `toString` of
     * `Any`. That member has uses through each other type, so only a member that the `expect` class declares counts.
     */
    fun expects(actual: KtNamedDeclaration): List<KtNamedDeclaration> {
        val matched =
            observation.observedAnalyze(actual) {
                (nativeSymbol(actual) as? KaDeclarationSymbol)?.getExpectsForActual().orEmpty().mapNotNull {
                    it.psi as? KtNamedDeclaration
                }
            }
        return when (val owner = actual.owningClass()) {
            null -> matched
            else -> {
                val owners = expects(owner)
                matched.filter { expect -> owners.any { it == expect.owningClass() } }
            }
        }
    }

    /**
     * The compiler matches an `actual` with its `expect`, but not the reverse. Each declaration of the project that has
     * the same name, or that the matching class owns, is a candidate.
     */
    fun actuals(expect: KtNamedDeclaration): List<PsiNamedElement> =
        when (val owner = expect.owningClass()) {
            null -> named(expect).filter { it.matches(expect) }
            else ->
                actuals(owner).flatMap { actual ->
                    when (actual) {
                        is KtClassOrObject -> actual.members(expect).filter { it is KtEnumEntry || it.matches(expect) }
                        is KtTypeAlias -> aliasedMembers(actual, expect)
                        else -> emptyList()
                    }
                }
        }

    fun aliasedClasses(actuals: List<PsiNamedElement>): List<PsiNamedElement> =
        actuals.filterIsInstance<KtTypeAlias>().mapNotNull(::aliasedClass).distinct()

    fun aliasedClass(alias: KtTypeAlias): PsiNamedElement? =
        observation.observedAnalyze(alias) { expandedSymbol(alias)?.psi as? PsiNamedElement }

    private fun KaSession.expandedSymbol(alias: KtTypeAlias): KaClassSymbol? =
        (nativeSymbol(alias) as? KaTypeAliasSymbol)?.expandedType?.expandedSymbol

    /**
     * An `actual typealias` gives its class, and the members and constructors of that class, to an `expect` class. They
     * have no `actual` modifier.
     */
    fun expectsThroughAliases(subject: PsiNamedElement, throughClass: Boolean): List<PsiNamedElement> {
        val member =
            when (subject) {
                is KtNamedDeclaration -> subject.owningClass()?.name
                is PsiMember -> subject.containingClass?.name
                else -> null
            }
        val ofClass = member == null && throughClass && (subject is KtClassOrObject || subject is PsiClass)
        val owner = if (ofClass) subject.name else member
        if (owner == null) return emptyList()
        val project = subject.project
        val aliases =
            observation.call(IntellijReadCall.NAMED_DECLARATION_INDEX) {
                KotlinTypeAliasByExpansionShortNameIndex[owner, project, GlobalSearchScope.projectScope(project)]
            }
        val actuals = aliases.filter { it.hasModifier(KtTokens.ACTUAL_KEYWORD) }.inSourceOrder()
        if (ofClass) return actuals.filter { aliasedClass(it) == subject }.flatMap(::expects)
        return actuals.flatMap(::expects).filterIsInstance<KtClassOrObject>().flatMap { expect ->
            val declared =
                if (subject.isConstructor()) listOfNotNull(expect.primaryConstructor) + expect.secondaryConstructors
                else expect.declarations.filterIsInstance<KtNamedDeclaration>().filter { it.name == subject.name }
            declared.filter { subject in actuals(it) }
        }
    }

    private fun PsiNamedElement.isConstructor(): Boolean =
        this is KtConstructor<*> || (this is PsiMethod && isConstructor)

    private fun KtNamedDeclaration.matches(expect: KtNamedDeclaration): Boolean = expect in expects(this)

    private fun named(expect: KtNamedDeclaration): List<KtNamedDeclaration> {
        val name = expect.name
        if (name == null) return emptyList()
        val project = expect.project
        val everywhere = GlobalSearchScope.projectScope(project)
        val declarations =
            observation.call(IntellijReadCall.NAMED_DECLARATION_INDEX) {
                when (expect) {
                    is KtClassOrObject ->
                        KotlinClassShortNameIndex[name, project, everywhere] +
                            KotlinTypeAliasShortNameIndex[name, project, everywhere]
                    is KtNamedFunction -> KotlinFunctionShortNameIndex[name, project, everywhere]
                    is KtProperty -> KotlinPropertyShortNameIndex[name, project, everywhere]
                    else -> emptyList()
                }
            }
        return declarations.filter { it.hasModifier(KtTokens.ACTUAL_KEYWORD) }.inSourceOrder()
    }

    private fun KtClassOrObject.members(expect: KtNamedDeclaration): List<KtNamedDeclaration> {
        if (expect is KtConstructor<*>) return listOfNotNull(primaryConstructor) + secondaryConstructors
        val properties = primaryConstructorParameters.filter { it.hasValOrVar() }
        return (properties + declarations.filterIsInstance<KtNamedDeclaration>()).filter {
            it.name == expect.name && (it is KtEnumEntry) == (expect is KtEnumEntry)
        }
    }

    /** The members that the class of [alias] declares with the kind, the name and the parameter types of [expect]. */
    private fun aliasedMembers(alias: KtTypeAlias, expect: KtNamedDeclaration): List<PsiNamedElement> {
        val name = expect.name
        if (name == null) return emptyList()
        val shape = observation.observedAnalyze(expect) { (nativeSymbol(expect) as? KaCallableSymbol)?.let(::shape) }
        return observation.observedAnalyze(alias) {
            val members = expandedSymbol(alias)?.declaredMemberScope
            val candidates: Sequence<KaCallableSymbol> =
                when {
                    members == null -> emptySequence()
                    expect is KtConstructor<*> -> members.constructors
                    else -> members.callables(Name.identifier(name))
                }
            candidates
                .filter { member -> shape != null && shape.matches(shape(member), ::expandedClass) }
                .mapNotNull { it.psi as? PsiNamedElement }
                .toList()
        }
    }
}

private fun <Declaration : KtDeclaration> Collection<Declaration>.inSourceOrder(): List<Declaration> =
    sortedWith(compareBy({ it.containingFile.virtualFile?.path.orEmpty() }, { it.textOffset }))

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
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.scopes.KaScope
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

/** Whether a declaration is common to all platforms or is one half of an `expect` and `actual` pair. */
internal enum class PlatformRole {
    COMMON,
    EXPECT,
    ACTUAL,
}

/** A member of an `expect` or `actual` class has the role of its class. The compiler confirms each match. */
internal fun KtDeclaration.platformRole(): PlatformRole =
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

/** Finds the pairs of `expect` and `actual` declarations, directly or through a typealias or a supertype. */
internal class CounterpartReader(private val observation: IntellijReadObservation) {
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
            else -> actuals(owner).flatMap { declaredMembers(it, expect) }
        }

    private fun declaredMembers(actual: PsiNamedElement, expect: KtNamedDeclaration): List<PsiNamedElement> =
        when (actual) {
            is KtClassOrObject -> actual.members(expect).filter { it is KtEnumEntry || it.matches(expect) }
            is KtTypeAlias -> aliasedMembers(actual, expect)
            else -> emptyList()
        }

    /**
     * Each `actual` class or typealias whose class only inherits the member [expect]. A use of the inherited member can
     * have a receiver of any other subclass, so it does not prove a use of [expect].
     */
    fun inheriting(expect: KtNamedDeclaration): List<PsiNamedElement> {
        val owner = expect.owningClass()
        return if (owner == null || (expect !is KtNamedFunction && expect !is KtProperty)) emptyList()
        else actuals(owner).filter { declaredMembers(it, expect).isEmpty() }
    }

    /** Each member of an `expect` class that runs [subject], because the `actual` class only inherits [subject]. */
    fun expectsThroughSubclasses(subject: PsiNamedElement): List<PsiNamedElement> {
        val name = subject.name
        val isMember =
            when (subject) {
                is KtNamedFunction -> subject.owningClass() != null
                is KtProperty -> subject.owningClass() != null
                is PsiMethod -> !subject.isConstructor
                else -> false
            }
        if (name == null || !isMember) return emptyList()
        val project = subject.project
        val everywhere = GlobalSearchScope.projectScope(project)
        val members =
            observation.call(IntellijReadCall.NAMED_DECLARATION_INDEX) {
                if (subject is KtProperty) KotlinPropertyShortNameIndex[name, project, everywhere]
                else KotlinFunctionShortNameIndex[name, project, everywhere]
            }
        return members
            .filter { it != subject && it.platformRole() == PlatformRole.EXPECT }
            .inSourceOrder()
            .filter { expect -> inheriting(expect).any { subject in inheritedMembers(it, expect) } }
    }

    private fun inheritedMembers(actual: PsiNamedElement, expect: KtNamedDeclaration): List<PsiNamedElement> =
        when (actual) {
            is KtClassOrObject ->
                matchingMembers(actual, expect) { (nativeSymbol(actual) as? KaClassSymbol)?.memberScope }
            is KtTypeAlias -> matchingMembers(actual, expect) { expandedSymbol(actual)?.memberScope }
            else -> emptyList()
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
    private fun aliasedMembers(alias: KtTypeAlias, expect: KtNamedDeclaration): List<PsiNamedElement> =
        matchingMembers(alias, expect) { expandedSymbol(alias)?.declaredMemberScope }

    private fun matchingMembers(
        actual: KtDeclaration,
        expect: KtNamedDeclaration,
        scope: KaSession.() -> KaScope?,
    ): List<PsiNamedElement> {
        val name = expect.name
        if (name == null) return emptyList()
        val shape = observation.observedAnalyze(expect) { (nativeSymbol(expect) as? KaCallableSymbol)?.let(::shape) }
        return observation.observedAnalyze(actual) {
            val members = scope()
            val candidates: Sequence<KaCallableSymbol> =
                when {
                    members == null -> emptySequence()
                    expect is KtConstructor<*> -> members.constructors
                    else -> members.callables(Name.identifier(name))
                }
            candidates
                .filter { member -> shape != null && shape.matches(shape(member), ::expandedClass) }
                .mapNotNull { it.fakeOverrideOriginal.psi as? PsiNamedElement }
                .toList()
        }
    }
}

private fun <Declaration : KtDeclaration> Collection<Declaration>.inSourceOrder(): List<Declaration> =
    sortedWith(compareBy({ it.containingFile.virtualFile?.path.orEmpty() }, { it.textOffset }))

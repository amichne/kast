package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.DirectClassInheritorsSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.Processor
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearch
import io.github.amichne.kast.workspace.intellij.read.search
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.kotlin.psi.KtConstructorDelegationReferenceExpression
import org.jetbrains.kotlin.psi.KtUserType

/**
 * A constructor delegation call `this(...)` or `super(...)` has keyword text, so the class-name search of native
 * reference search never visits it. The `this` calls of a constructor are in its own class; the `super` calls are in
 * the direct subclasses of that class. Each explicit call enters the inventory through the reference of its keyword,
 * and confirmation still proves its exact target. An implicit `super()` call has no text to anchor: when it can call
 * the subject, the partition is blocked instead of complete.
 */
internal class ConstructorDelegationCalls(subject: PsiNamedElement, meaning: RelationMeaning) {
    private val target = DelegationTarget.of(subject, meaning)
    private val observed = hashSetOf<PsiElement>()

    /** Native search may already give a delegation call; such a call does not enter the inventory again. */
    fun observe(reference: PsiReference) {
        if (reference.element is KtConstructorDelegationReferenceExpression) observed += reference.element
    }

    fun forEach(
        observation: IntellijReadObservation,
        scope: GlobalSearchScope,
        admission: NativeRelationScopeAdmission,
        block: (RelationLimitation) -> Boolean,
        process: (PsiReference) -> Boolean,
    ): Boolean =
        when (val selected = target) {
            DelegationTarget.None -> true
            is DelegationTarget.Constructor ->
                try {
                    admission.check()
                    when (val subclasses = selected.subclasses(observation, scope, admission)) {
                        DirectSubclasses.Unavailable -> block(RelationLimitation.PROVIDER_INCOMPLETE)
                        is DirectSubclasses.Found ->
                            selected.sites(subclasses).all { site ->
                                admission.check()
                                when (site) {
                                    is DelegationSite.Anchored ->
                                        site.references.filterNot { it.element in observed }.all(process)
                                    DelegationSite.Unanchored -> block(RelationLimitation.UNSUPPORTED_ITEM)
                                    DelegationSite.Excluded -> true
                                }
                            }
                    }
                } catch (_: NativeRelationScopeStopped) {
                    false
                }
        }
}

private sealed interface DelegationTarget {
    data object None : DelegationTarget

    /** [callableWithoutArguments] holds when an implicit `super()` call of a subclass can select this constructor. */
    class Constructor(private val owner: KtClassOrObject, private val callableWithoutArguments: Boolean) :
        DelegationTarget {
        /** The delegation calls of the owner's own secondary constructors, then those of its direct subclasses. */
        fun sites(subclasses: DirectSubclasses.Found): Sequence<DelegationSite> =
            owner.delegationCalls().map(::ownSite) +
                subclasses.classes.asSequence().flatMap { it.delegationCalls() }.map(::inheritedSite)

        private fun ownSite(call: DelegationCall): DelegationSite =
            when (call) {
                is DelegationCall.This -> call.site()
                is DelegationCall.Super,
                DelegationCall.Implicit -> DelegationSite.Excluded
            }

        private fun inheritedSite(call: DelegationCall): DelegationSite =
            when (call) {
                is DelegationCall.Super -> call.site()
                DelegationCall.Implicit ->
                    if (callableWithoutArguments) DelegationSite.Unanchored else DelegationSite.Excluded
                is DelegationCall.This -> DelegationSite.Excluded
            }

        /**
         * The stub index holds no local class, and a local class has its subclasses in its own file. A subclass names
         * its superclass in its supertype list, so that name selects the local candidates.
         */
        fun subclasses(
            observation: IntellijReadObservation,
            scope: GlobalSearchScope,
            admission: NativeRelationScopeAdmission,
        ): DirectSubclasses =
            if (owner.isLocal) {
                localSubclasses(scope)
            } else
                when (val light = owner.toLightClass()) {
                    null -> DirectSubclasses.Unavailable
                    else -> indexedSubclasses(light, observation, scope, admission)
                }

        /** Only a file inside [scope] is read; outside it, no subclass can enter the inventory. */
        private fun localSubclasses(scope: GlobalSearchScope): DirectSubclasses =
            when (val file = owner.containingFile.virtualFile) {
                null -> DirectSubclasses.Unavailable
                else ->
                    DirectSubclasses.Found(
                        if (scope.contains(file)) {
                            PsiTreeUtil.collectElementsOfType(owner.containingFile, KtClassOrObject::class.java)
                                .filter { candidate -> candidate != owner && candidate.namesSuperclass(owner) }
                        } else emptyList()
                    )
            }

        private fun indexedSubclasses(
            light: KtLightClass,
            observation: IntellijReadObservation,
            scope: GlobalSearchScope,
            admission: NativeRelationScopeAdmission,
        ): DirectSubclasses {
            val classes = mutableListOf<KtClassOrObject>()
            // A direct inheritor query reads the same class index as a definitions search.
            val _ =
                observation.search(IntellijReadSearch.DEFINITIONS) { search ->
                    ProgressManager.checkCanceled()
                    DirectClassInheritorsSearch.search(light, admission.wrap(scope), false)
                        .forEach(
                            Processor { inheritor ->
                                search.callbackEntered()
                                admission.check()
                                // A Java subclass delegates through Java syntax, which native reference search reads.
                                when (val origin = (inheritor as? KtLightClass)?.kotlinOrigin) {
                                    null -> Unit
                                    else -> classes += origin
                                }
                                true
                            }
                        )
                }
            return DirectSubclasses.Found(
                classes.sortedWith(compareBy({ it.containingFile.virtualFile?.path.orEmpty() }, { it.textOffset }))
            )
        }
    }

    companion object {
        fun of(subject: PsiNamedElement, meaning: RelationMeaning): DelegationTarget =
            when (meaning) {
                RelationMeaning.References,
                RelationMeaning.Callers -> constructor(subject)
                // A type use names a class, and the other meanings never enter reference inventory.
                RelationMeaning.TypeUses,
                RelationMeaning.Callees,
                RelationMeaning.Implementations,
                RelationMeaning.Inheritors,
                RelationMeaning.Overrides,
                RelationMeaning.Supers -> None
            }

        private fun constructor(subject: PsiNamedElement): DelegationTarget =
            when (subject) {
                is KtConstructor<*> ->
                    Constructor(
                        subject.getContainingClassOrObject(),
                        subject.valueParameters.all { it.hasDefaultValue() || it.isVarArg },
                    )
                else -> None
            }
    }
}

private sealed interface DirectSubclasses {
    data class Found(val classes: List<KtClassOrObject>) : DirectSubclasses

    /** The owner has no light class or no file, so its subclasses cannot be listed. */
    data object Unavailable : DirectSubclasses
}

private fun KtClassOrObject.namesSuperclass(owner: KtClassOrObject): Boolean = superTypeListEntries.any { entry ->
    PsiTreeUtil.findChildOfType(entry, KtUserType::class.java)?.referencedName == owner.name
}

/** The syntax of one delegation call of a secondary constructor. */
private sealed interface DelegationCall {
    data class This(val keyword: KtConstructorDelegationReferenceExpression) : DelegationCall

    data class Super(val keyword: KtConstructorDelegationReferenceExpression) : DelegationCall

    /** A secondary constructor without a delegation call delegates to `super()`. */
    data object Implicit : DelegationCall
}

private sealed interface DelegationSite {
    data class Anchored(val references: List<PsiReference>) : DelegationSite

    /** A call that can select the subject but has no keyword reference to anchor an occurrence. */
    data object Unanchored : DelegationSite

    /** A call that cannot select the subject: a `super` call of the own class or a `this` call of a subclass. */
    data object Excluded : DelegationSite
}

private fun KtClassOrObject.delegationCalls(): Sequence<DelegationCall> =
    secondaryConstructors.asSequence().mapNotNull { it.getDelegationCallOrNull() }.map { it.classified() }

private fun KtConstructorDelegationCall.classified(): DelegationCall =
    when (val keyword = calleeExpression) {
        null -> DelegationCall.Implicit
        else ->
            when {
                isImplicit -> DelegationCall.Implicit
                isCallToThis -> DelegationCall.This(keyword)
                else -> DelegationCall.Super(keyword)
            }
    }

private fun DelegationCall.This.site(): DelegationSite = keyword.anchoredSite()

private fun DelegationCall.Super.site(): DelegationSite = keyword.anchoredSite()

private fun KtConstructorDelegationReferenceExpression.anchoredSite(): DelegationSite =
    when (val references = references.toList()) {
        emptyList<PsiReference>() -> DelegationSite.Unanchored
        else -> DelegationSite.Anchored(references)
    }

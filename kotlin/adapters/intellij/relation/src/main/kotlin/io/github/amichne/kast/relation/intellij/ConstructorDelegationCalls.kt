package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiClass
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiEnumConstant
import com.intellij.psi.PsiMethod
import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.PsiReferenceExpression
import com.intellij.psi.impl.light.LightMemberReference
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.psi.search.searches.DirectClassInheritorsSearch
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.Processor
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCall
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.IntellijReadSearch
import io.github.amichne.kast.workspace.intellij.read.call
import io.github.amichne.kast.workspace.intellij.read.search
import org.jetbrains.kotlin.asJava.classes.KtLightClass
import org.jetbrains.kotlin.asJava.toLightClass
import org.jetbrains.kotlin.idea.stubindex.KotlinSuperClassIndex
import org.jetbrains.kotlin.idea.stubindex.KotlinTypeAliasByExpansionShortNameIndex
import org.jetbrains.kotlin.psi.KtClass
import org.jetbrains.kotlin.psi.KtClassOrObject
import org.jetbrains.kotlin.psi.KtConstructor
import org.jetbrains.kotlin.psi.KtConstructorCalleeExpression
import org.jetbrains.kotlin.psi.KtConstructorDelegationCall
import org.jetbrains.kotlin.psi.KtConstructorDelegationReferenceExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtSuperTypeCallEntry
import org.jetbrains.kotlin.psi.KtUserType
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * A delegation call `this(...)` or `super(...)` has keyword text, and a compiler adds a missing `super()`, so the
 * class-name search of native reference search visits neither. The `this` calls of a class are in the class; the
 * `super` calls are in its direct subclasses. There, `class Sub : Base(1)` calls the constructor by the class name, and
 * native search for a Java constructor with parameters leaves that call out too. Each call enters the inventory through
 * its own reference, and confirmation still proves its exact target. A constructor read admits the calls of that
 * constructor, and a read of a class admits the calls of each of its constructors.
 */
internal class ConstructorDelegationCalls(subject: PsiNamedElement, meaning: RelationMeaning) {
    private val target = DelegationTarget.of(subject, meaning)
    private val observed = hashSetOf<PsiElement>()

    /** Native search may already give a delegation call; such a call does not enter the inventory again. */
    fun observe(reference: PsiReference) {
        val element = reference.element
        val delegates =
            when (element) {
                is KtConstructorDelegationReferenceExpression,
                is PsiReferenceExpression,
                is PsiEnumConstant -> true
                is KtNameReferenceExpression -> element.namesConstructedType()
                else -> false
            }
        if (delegates) observed += element
    }

    /** Native search names an added Java `super()` by a synthetic reference that no element holds. */
    fun replaces(reference: PsiReference): Boolean =
        when (target) {
            DelegationTarget.None -> false
            is DelegationTarget.Constructed -> reference is LightMemberReference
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
            is DelegationTarget.Constructed ->
                try {
                    admission.check()
                    when (val subclasses = selected.owner.subclasses(observation, scope, admission)) {
                        DirectSubclasses.Unavailable -> block(RelationLimitation.PROVIDER_INCOMPLETE)
                        is DirectSubclasses.Found ->
                            selected.sites(subclasses).all { site ->
                                admission.check()
                                when (site) {
                                    is DelegationSite.Anchored ->
                                        site.references.filterNot { it.element in observed }.all(process)
                                    DelegationSite.Unanchored -> block(RelationLimitation.UNSUPPORTED_ITEM)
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

    class Constructed(val owner: DelegatingClass) : DelegationTarget {
        /** The `this` calls of the owner, then the `super` calls of its direct subclasses. */
        fun sites(subclasses: DirectSubclasses.Found): Sequence<DelegationSite> =
            owner.delegations(DelegationKind.THIS) +
                subclasses.classes.asSequence().flatMap { it.delegations(DelegationKind.SUPER) }
    }

    companion object {
        fun of(subject: PsiNamedElement, meaning: RelationMeaning): DelegationTarget =
            when (meaning) {
                RelationMeaning.References,
                RelationMeaning.Callers -> constructor(subject).orElse { constructedClass(subject) }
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
                is KtConstructor<*> -> Constructed(DelegatingClass.Kotlin(subject.getContainingClassOrObject()))
                is PsiMethod ->
                    subject.containingClass
                        ?.takeIf { subject.isConstructor }
                        ?.let { Constructed(DelegatingClass.Java(it, readsConstants = true)) } ?: None
                else -> None
            }

        /** A named object and an interface have no constructor to call. */
        private fun constructedClass(subject: PsiNamedElement): DelegationTarget =
            when (subject) {
                is KtClass -> if (subject.isInterface()) None else Constructed(DelegatingClass.Kotlin(subject))
                is PsiClass -> if (subject.isInterface) None else Constructed(DelegatingClass.Java(subject))
                else -> None
            }
    }
}

private inline fun DelegationTarget.orElse(other: () -> DelegationTarget): DelegationTarget =
    when (this) {
        DelegationTarget.None -> other()
        is DelegationTarget.Constructed -> this
    }

private enum class DelegationKind {
    THIS,
    SUPER,
}

/** A class whose constructors run other constructors of the class or of its superclass. */
private sealed interface DelegatingClass {
    fun delegations(kind: DelegationKind): Sequence<DelegationSite>

    fun subclasses(
        observation: IntellijReadObservation,
        scope: GlobalSearchScope,
        admission: NativeRelationScopeAdmission,
    ): DirectSubclasses

    /** With [readsConstants], each constant of an enum is a call of the class's own constructor. */
    class Java(private val declaration: PsiClass, private val readsConstants: Boolean = false) : DelegatingClass {
        override fun delegations(kind: DelegationKind): Sequence<DelegationSite> =
            written(kind) + if (kind == DelegationKind.THIS && readsConstants) constants() else emptySequence()

        private fun constants(): Sequence<DelegationSite> =
            declaration.fields.asSequence().filterIsInstance<PsiEnumConstant>().map { constant ->
                when (val reference = constant.reference) {
                    null -> DelegationSite.Unanchored
                    else -> DelegationSite.Anchored(listOf(reference))
                }
            }

        private fun written(kind: DelegationKind): Sequence<DelegationSite> =
            declaration
                .javaDelegations()
                .asSequence()
                .filter { it.callsOwnClass == (kind == DelegationKind.THIS) }
                .map { DelegationSite.Anchored(listOf(it)) }

        override fun subclasses(
            observation: IntellijReadObservation,
            scope: GlobalSearchScope,
            admission: NativeRelationScopeAdmission,
        ): DirectSubclasses = observation.indexedSubclasses(declaration, scope, admission)
    }

    class Kotlin(private val declaration: KtClassOrObject) : DelegatingClass {
        override fun delegations(kind: DelegationKind): Sequence<DelegationSite> =
            declaration.secondaryConstructors
                .asSequence()
                .mapNotNull { it.getDelegationCallOrNull() }
                .filter { it.isCallToThis == (kind == DelegationKind.THIS) }
                .map { it.anchoredSite() } + if (kind == DelegationKind.SUPER) superclassCalls() else emptySequence()

        /** An enum entry calls its enum's constructor without the name, and it is no subclass of the enum. */
        private fun superclassCalls(): Sequence<DelegationSite> =
            declaration.superTypeListEntries
                .asSequence()
                .filterIsInstance<KtSuperTypeCallEntry>()
                .mapNotNull { it.calleeExpression.constructorReferenceExpression as? KtNameReferenceExpression }
                .map { it.anchoredSite() }

        /**
         * The stub index holds no local class, and a local class has its subclasses in its own file. A subclass names
         * its superclass in its supertype list, so that name selects the local candidates.
         */
        override fun subclasses(
            observation: IntellijReadObservation,
            scope: GlobalSearchScope,
            admission: NativeRelationScopeAdmission,
        ): DirectSubclasses =
            if (declaration.isLocal) {
                localSubclasses(scope)
            } else
                when (val light = declaration.toLightClass()) {
                    null -> namedSubclasses(observation, scope, admission)
                    else -> observation.indexedSubclasses(light, scope, admission)
                }

        /**
         * An `expect` class and a class of a target other than the JVM have no light class, and no Java class extends
         * them. The index gives each class that names the owner, or a typealias of it, in its supertype list.
         */
        private fun namedSubclasses(
            observation: IntellijReadObservation,
            scope: GlobalSearchScope,
            admission: NativeRelationScopeAdmission,
        ): DirectSubclasses {
            val name = declaration.name ?: return DirectSubclasses.Unavailable
            val project = declaration.project
            val names = linkedSetOf(name)
            val pending = ArrayDeque(names)
            while (pending.isNotEmpty()) {
                admission.check()
                KotlinTypeAliasByExpansionShortNameIndex[pending.removeFirst(), project, scope].mapNotNull { it.name }
                    .filterTo(pending, names::add)
            }
            val classes =
                observation.call(IntellijReadCall.NAMED_DECLARATION_INDEX) {
                    names.flatMap { KotlinSuperClassIndex[it, project, scope] }
                }
            return DirectSubclasses.Found(classes.distinct().map(::Kotlin))
        }

        /** Only a file inside [scope] is read; outside it, no subclass can enter the inventory. */
        private fun localSubclasses(scope: GlobalSearchScope): DirectSubclasses =
            when (val file = declaration.containingFile.virtualFile) {
                null -> DirectSubclasses.Unavailable
                else ->
                    DirectSubclasses.Found(
                        if (scope.contains(file)) {
                            PsiTreeUtil.collectElementsOfType(declaration.containingFile, KtClassOrObject::class.java)
                                .filter { it != declaration && it.namesSuperclass(declaration) }
                                .map(::Kotlin)
                        } else emptyList()
                    )
            }
    }
}

private fun IntellijReadObservation.indexedSubclasses(
    owner: PsiClass,
    scope: GlobalSearchScope,
    admission: NativeRelationScopeAdmission,
): DirectSubclasses {
    val classes = mutableListOf<PsiNamedElement>()
    // A direct inheritor query reads the same class index as a definitions search.
    val _ =
        search(IntellijReadSearch.DEFINITIONS) { search ->
            ProgressManager.checkCanceled()
            DirectClassInheritorsSearch.search(owner, admission.wrap(scope), false)
                .forEach(
                    Processor { inheritor ->
                        search.callbackEntered()
                        admission.check()
                        classes += (inheritor as? KtLightClass)?.kotlinOrigin ?: inheritor
                        true
                    }
                )
        }
    return DirectSubclasses.Found(
        classes
            .sortedWith(compareBy({ it.containingFile?.virtualFile?.path.orEmpty() }, { it.textOffset }))
            .mapNotNull { subclass ->
                when (subclass) {
                    is KtClassOrObject -> DelegatingClass.Kotlin(subclass)
                    is PsiClass -> DelegatingClass.Java(subclass)
                    else -> null
                }
            }
    )
}

private sealed interface DirectSubclasses {
    data class Found(val classes: List<DelegatingClass>) : DirectSubclasses

    /** The owner has no name or no file, so its subclasses cannot be listed. */
    data object Unavailable : DirectSubclasses
}

private fun KtClassOrObject.namesSuperclass(owner: KtClassOrObject): Boolean = superTypeListEntries.any { entry ->
    PsiTreeUtil.findChildOfType(entry, KtUserType::class.java)?.referencedName == owner.name
}

private sealed interface DelegationSite {
    data class Anchored(val references: List<PsiReference>) : DelegationSite

    /** A call that can select the subject but has no reference to anchor an occurrence. */
    data object Unanchored : DelegationSite
}

private fun KtConstructorDelegationCall.anchoredSite(): DelegationSite = calleeExpression.anchoredSite()

/** The name in `: Base(1)`, or in an annotation. Its type reference is the callee of the call. */
private fun KtNameReferenceExpression.namesConstructedType(): Boolean =
    getStrictParentOfType<KtConstructorCalleeExpression>() != null

private fun PsiElement?.anchoredSite(): DelegationSite =
    when (val references = this?.references?.toList().orEmpty()) {
        emptyList<PsiReference>() -> DelegationSite.Unanchored
        else -> DelegationSite.Anchored(references)
    }

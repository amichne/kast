package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiReference
import com.intellij.psi.util.PsiTreeUtil
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.psi.KtDestructuringDeclarationEntry
import org.jetbrains.kotlin.psi.KtImportDirective
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtSimpleNameExpression
import org.jetbrains.kotlin.psi.psiUtil.getStrictParentOfType

/**
 * ReferencesSearch can drop an unresolved name before the relation provider sees it. Check the indexed Kotlin names in
 * the same native universe, intersected with the declaration's use scope. Only callers can use an auxiliary callback
 * outside the destination. A site that can still name the subject adds a candidate for ordinary confirmation, never a
 * fact.
 */
internal sealed interface KotlinUnresolvedUses {
    fun observe(reference: PsiReference)

    fun forEach(
        admission: NativeRelationScopeAdmission,
        collector: IntellijRelationCollector,
        observation: IntellijReadObservation,
        process: (PsiReference) -> Boolean,
    ): Boolean

    data object None : KotlinUnresolvedUses {
        override fun observe(reference: PsiReference) = Unit

        override fun forEach(
            admission: NativeRelationScopeAdmission,
            collector: IntellijRelationCollector,
            observation: IntellijReadObservation,
            process: (PsiReference) -> Boolean,
        ) = true
    }

    private class Named(
        private val subject: KotlinUseTarget.Named,
        private val destination: CompiledRelationScope,
        private val sources: CompiledRelationScope,
    ) : KotlinUnresolvedUses {
        private val known = hashSetOf<KtSimpleNameExpression>()

        override fun observe(reference: PsiReference) {
            (reference.element as? KtSimpleNameExpression)?.let(known::add)
        }

        override fun forEach(
            admission: NativeRelationScopeAdmission,
            collector: IntellijRelationCollector,
            observation: IntellijReadObservation,
            process: (PsiReference) -> Boolean,
        ): Boolean {
            val work = SelectorWork(collector)
            val exhausted =
                observation.forEachKotlinName(subject.project, indexedNames(work), admission) { site ->
                    when {
                        isMergedAt(site, observation) ->
                            process(site.mainReference) &&
                                aliasUses(site)
                                    .filter { it !in known && canContribute(it) }
                                    .all { use ->
                                        work.reserve() && (!isMergedAt(use, observation) || process(use.mainReference))
                                    }
                        subject.isOpenAt(site, observation) -> process(site.mainReference)
                        else -> true
                    }
                }
            return work.finish(exhausted)
        }

        /** The platform search gives such a site to one of the merged declarations only. */
        private fun isMergedAt(site: KtSimpleNameExpression, observation: IntellijReadObservation): Boolean =
            canBeMerged &&
                when (val use = observation.mergedUse(site.mainReference)) {
                    MergedUse.Unproven -> true
                    is MergedUse.Proven -> subject.declaration in use.declarations
                }

        private val canBeMerged = subject.declaration.canBeMerged()

        private fun indexedNames(work: SelectorWork) =
            KotlinNameSearch(
                name = subject.name,
                scope = sources.nativeScope,
                restrict = { it.intersectWith(subject.declaration.namedScope()) },
                packages = destination.constraints.packageName?.let { KotlinNamePackages(it, auxiliary) },
                eligible = { site ->
                    site !in known &&
                        (subject.canBeNamedAt(site) || canBeMerged && site.isImported()) &&
                        canContribute(site)
                },
                reserve = work::reserve,
            )

        /**
         * A lambda can be registered in one file and invoked by a caller in another. The name that registers it can be
         * an alias, so an import can lead to it.
         */
        private val auxiliary: ((KtSimpleNameExpression) -> Boolean)? =
            if (destination.request.meaning == RelationMeaning.Callers)
                { site ->
                    site is KtNameReferenceExpression &&
                        (canBeMerged && site.isImported() ||
                            IntellijCallbackCallerProjection.isCandidate(site.mainReference))
                }
            else null

        private fun canContribute(site: KtSimpleNameExpression): Boolean {
            val file = site.containingFile.virtualFile
            return file != null && destination.nativeScope.contains(file) || auxiliary?.invoke(site) == true
        }
    }

    companion object {
        fun select(
            subject: KotlinUseTarget,
            destination: CompiledRelationScope,
            sources: CompiledRelationScope,
        ): KotlinUnresolvedUses =
            when (subject) {
                KotlinUseTarget.None -> None
                is KotlinUseTarget.Named ->
                    // A type use names a class, and a class name needs no receiver.
                    if (destination.request.meaning == RelationMeaning.TypeUses) None
                    else Named(subject, destination, sources)
            }
    }
}

/** An alias has effect in the file of its import only, and does not contain the name that the word index finds. */
private fun aliasUses(site: KtSimpleNameExpression): List<KtSimpleNameExpression> {
    val alias = site.getStrictParentOfType<KtImportDirective>()?.aliasName
    if (alias == null) return emptyList()
    return PsiTreeUtil.collectElementsOfType(site.containingFile, KtSimpleNameExpression::class.java).filter {
        it.getReferencedName() == alias
    }
}

/** The index serializes reservations. Only the caller mutates the partition after all workers have returned. */
internal class SelectorWork(private val collector: IntellijRelationCollector) {
    private var grant = CallbackWorkAdmission.READY

    fun reserve(): Boolean {
        if (grant == CallbackWorkAdmission.READY) grant = collector.admitCallbackWork()
        return grant == CallbackWorkAdmission.READY
    }

    fun finish(exhausted: Boolean): Boolean =
        when (grant) {
            CallbackWorkAdmission.TIME_LIMIT_REACHED -> collector.blockPartition(RelationLimitation.TIME_LIMIT_REACHED)
            CallbackWorkAdmission.WORK_LIMIT_REACHED -> collector.blockPartition(RelationLimitation.WORK_LIMIT_REACHED)
            CallbackWorkAdmission.READY -> exhausted
        }
}

/**
 * K2 can select an unrelated declaration on a recovered type, and it can select one overload although an argument has
 * no type. Such a selection proves nothing about the subject. Recheck the site at confirmation, including on retained
 * pages, without admitting the site as a fact.
 */
internal fun IntellijReferenceTargetResult.unlessOpen(
    reference: KtReference,
    plan: IntellijRelationPlan.References,
    observation: IntellijReadObservation,
): IntellijReferenceTargetResult {
    if (this == IntellijReferenceTargetResult.Unresolved) return this
    val site = reference.element
    val target = plan.kotlinTarget
    val open =
        target is KotlinUseTarget.Named && site is KtSimpleNameExpression && target.isOpenAt(site, observation) ||
            (site is KtDestructuringDeclarationEntry || plan.conventionSyntax?.admits(site) == true) &&
                site.hasOpenConventionOperand(observation)
    return if (open) IntellijReferenceTargetResult.Unresolved else this
}

/**
 * An import and a callable reference call nothing, so a read of callers does not confirm their target. But an import
 * with an alias stands for calls that do not contain the name, and an inline function can call `door::open` where it
 * stands.
 */
internal fun KotlinUseTarget.hidesCallAt(reference: KtReference, observation: IntellijReadObservation): Boolean {
    val site = reference.element
    return this is KotlinUseTarget.Named &&
        isCompiled &&
        site is KtSimpleNameExpression &&
        (site.isImported() || reference.callableReferenceExpression() != null) &&
        isOpenAt(site, observation)
}

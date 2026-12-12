@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.relation.intellij

import com.intellij.psi.PsiNamedElement
import com.intellij.psi.PsiReference
import com.intellij.psi.search.PsiSearchHelper
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import io.github.amichne.kast.workspace.intellij.read.observedAnalyze
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.types.KaErrorType
import org.jetbrains.kotlin.idea.references.KtReference
import org.jetbrains.kotlin.idea.references.mainReference
import org.jetbrains.kotlin.lexer.KtTokens
import org.jetbrains.kotlin.name.Name
import org.jetbrains.kotlin.psi.KtCallExpression
import org.jetbrains.kotlin.psi.KtClassBody
import org.jetbrains.kotlin.psi.KtExpression
import org.jetbrains.kotlin.psi.KtNameReferenceExpression
import org.jetbrains.kotlin.psi.KtNamedFunction
import org.jetbrains.kotlin.psi.KtParenthesizedExpression
import org.jetbrains.kotlin.psi.KtPostfixExpression
import org.jetbrains.kotlin.psi.KtQualifiedExpression

/**
 * ReferencesSearch can drop an unresolved call before the relation provider sees it. Check indexed Kotlin selectors in
 * the same native universe, intersected with the declaration's use scope. Only callers can use an auxiliary callback
 * outside the destination. A failed receiver proof adds a candidate for ordinary confirmation, never a fact.
 */
internal sealed interface KotlinMemberCallSearch {
    fun observe(reference: PsiReference)

    fun forEachUnresolved(
        admission: NativeRelationScopeAdmission,
        collector: IntellijRelationCollector,
        observation: IntellijReadObservation,
        process: (PsiReference) -> Boolean,
    ): Boolean

    data object None : KotlinMemberCallSearch {
        override fun observe(reference: PsiReference) = Unit

        override fun forEachUnresolved(
            admission: NativeRelationScopeAdmission,
            collector: IntellijRelationCollector,
            observation: IntellijReadObservation,
            process: (PsiReference) -> Boolean,
        ) = true
    }

    private class Member(
        private val subject: KtNamedFunction,
        private val name: Name,
        private val destination: CompiledRelationScope,
        private val sources: CompiledRelationScope,
    ) : KotlinMemberCallSearch {
        private val known = hashSetOf<KtNameReferenceExpression>()
        private val parameters = subject.valueParameters

        // Overrides can inherit default arguments without writing them on the overriding declaration.
        private val minimum =
            if (subject.hasModifier(KtTokens.OVERRIDE_KEYWORD)) 0
            else parameters.count { !it.isVarArg && !it.hasDefaultValue() }
        private val hasVararg = parameters.any { it.isVarArg }

        // Package PSI is only available after the word-index search. Reserve work for those searches
        // after the package check so unrelated packages cannot spend the grant.
        private val checkPackage = destination.constraints.packageName != null

        override fun observe(reference: PsiReference) {
            (reference.element as? KtNameReferenceExpression)?.let(known::add)
        }

        override fun forEachUnresolved(
            admission: NativeRelationScopeAdmission,
            collector: IntellijRelationCollector,
            observation: IntellijReadObservation,
            process: (PsiReference) -> Boolean,
        ): Boolean {
            val work = SelectorWork(collector)
            val exhausted =
                observation.forEachKotlinName(subject.project, indexedNames(work), admission) { site ->
                    if (checkPackage) {
                        if (!canContribute(site)) return@forEachKotlinName true
                        if (!work.reserve()) return@forEachKotlinName false
                    }
                    !site.hasUnresolvedReceiver(observation) || process(site.mainReference)
                }
            return work.finish(exhausted)
        }

        private fun indexedNames(work: SelectorWork) =
            KotlinNameSearch(
                name = name,
                scope = sources.nativeScope,
                restrict = { it.intersectWith(PsiSearchHelper.getInstance(subject.project).getUseScope(subject)) },
                eligible = { eligible(it) && (checkPackage || canContribute(it)) },
                reserve = { checkPackage || work.reserve() },
            )

        /** A lambda can be registered in one file and invoked by a caller in another. */
        private fun canContribute(site: KtNameReferenceExpression): Boolean {
            val file = site.containingFile.virtualFile
            if (file != null && destination.nativeScope.contains(file)) {
                val constraint = destination.constraints.packageName
                val member = constraint.admitPackage { site.relationPackageEvidence() }
                if (member != IntellijRelationPackageAdmission.OUTSIDE_SCOPE) return true
            }
            return destination.request.meaning == RelationMeaning.Callers &&
                IntellijCallbackCallerProjection.isCandidate(site.mainReference)
        }

        private fun eligible(site: KtNameReferenceExpression): Boolean {
            if (site in known) return false
            val call = site.parent as? KtCallExpression ?: return false
            if (call.calleeExpression !== site || (call.parent as? KtQualifiedExpression)?.selectorExpression !== call)
                return false
            val count = call.valueArguments.size
            return count >= minimum && (hasVararg || count <= parameters.size)
        }
    }

    companion object {
        fun select(
            plan: IntellijRelationPlan.References,
            destination: CompiledRelationScope,
            sources: CompiledRelationScope,
        ): KotlinMemberCallSearch {
            if (destination.request.meaning == RelationMeaning.TypeUses) return None
            val subject = plan.subject as? KtNamedFunction ?: return None
            if (subject.parent !is KtClassBody || subject.receiverTypeReference != null) return None
            val name = subject.nameAsName ?: return None
            return Member(subject, name, destination, sources)
        }
    }
}

/** The index serializes reservations. Only the caller mutates the partition after all workers have returned. */
private class SelectorWork(private val collector: IntellijRelationCollector) {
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
 * K2 can select an extension on a recovered intermediate type. That different symbol cannot exclude the selected member
 * until its receiver resolves. Recheck the chain at confirmation, including on retained pages, without admitting the
 * site as a fact.
 */
internal fun IntellijReferenceTargetResult.checkMemberReceiver(
    reference: KtReference,
    subject: PsiNamedElement,
    observation: IntellijReadObservation,
): IntellijReferenceTargetResult {
    if (this != IntellijReferenceTargetResult.Different) return this
    if (subject !is KtNamedFunction || subject.parent !is KtClassBody || subject.receiverTypeReference != null)
        return this
    val site = reference.element as? KtNameReferenceExpression ?: return this
    if (site.getReferencedNameAsName() != subject.nameAsName) return this
    return if (site.hasUnresolvedReceiver(observation)) IntellijReferenceTargetResult.Unresolved else this
}

private fun KtNameReferenceExpression.hasUnresolvedReceiver(observation: IntellijReadObservation): Boolean {
    val call = parent as? KtCallExpression ?: return false
    val access = call.parent as? KtQualifiedExpression ?: return false
    if (call.calleeExpression !== this || access.selectorExpression !== call) return false
    return observation.observedAnalyze(this) { receiverChainHasError(access.receiverExpression) }
}

/**
 * An erroneous receiver can make K2 recover an intermediate call with an unrelated return type. In
 * `box.get().isAlive()`, for example, a missing type for `box` can leave `get()` with a non-error type. Only follow
 * receivers, never arguments or other expressions in the file.
 */
private fun KaSession.receiverChainHasError(receiver: KtExpression): Boolean =
    generateSequence(receiver) { current ->
            when (current) {
                is KtQualifiedExpression -> current.receiverExpression
                is KtParenthesizedExpression -> current.expression
                is KtPostfixExpression ->
                    if (current.operationToken == KtTokens.EXCLEXCL) current.baseExpression else null
                else -> null
            }
        }
        .any { it.expressionType is KaErrorType }

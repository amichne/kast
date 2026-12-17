package io.github.amichne.kast.relation.intellij

import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiMethod
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import org.jetbrains.kotlin.psi.KtNamedFunction

/** The erased value-parameter classifiers a rule names, and its extension receiver's classifier when it has one. */
internal data class RuleSignature(val parameters: List<String>, val receiver: String?) {
    val shape: RuleCandidateShape
        get() = RuleCandidateShape(parameters.size, receiver != null)
}

/** Member and top-level declarations share one bounded search. Only K2 can establish a match. */
internal class RuleCandidateSearch(val signature: RuleSignature) {
    private val matches = mutableMapOf<RuleDeclarationKey, BoundCallable>()
    var remaining = RuleFunctionCandidates.LIMIT
        private set

    /** A candidate of another [shape] is skipped before it uses capacity; only K2 compares the classifiers. */
    fun inspect(shape: RuleCandidateShape, candidate: () -> BoundCallable?): Boolean {
        ProgressManager.checkCanceled()
        if (shape != signature.shape) return true
        // Overflow can refute a singleton. It can never prove uniqueness or absence.
        if (remaining > 0 || matches.size == 1) candidate()?.let { matches.putIfAbsent(it.key, it) }
        if (remaining == 0) return false
        remaining--
        return matches.size < 2
    }

    fun finish(
        reference: QueryCallbackEffectRuleReferenceDocument,
        exhausted: Boolean,
    ): Refinement<BoundCallable, QueryDeclaredEffectSetFailureDocument> =
        when {
            matches.size > 1 -> Refinement.Rejected(QueryDeclaredEffectSetFailureDocument.RuleAmbiguous(reference))
            !exhausted -> Refinement.Rejected(QueryDeclaredEffectSetFailureDocument.RuleCandidateLimit(reference))
            matches.isEmpty() -> Refinement.Rejected(QueryDeclaredEffectSetFailureDocument.RuleUnresolved(reference))
            else -> Refinement.Refined(matches.values.single())
        }
}

/** [declaration] is live PSI and stays inside the binder's read action. */
internal data class BoundCallable(
    val key: RuleDeclarationKey,
    val signature: CanonicalCompilerSignature.Function,
    val declaration: RuleCallable?,
)

/** The live declaration a rule bound, which `kast declared-effects check` reads inside the binder's read action. */
internal sealed interface RuleCallable {
    data class Kotlin(val function: KtNamedFunction) : RuleCallable

    data class Java(val method: PsiMethod) : RuleCallable
}

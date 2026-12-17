package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetLoad
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckSetDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckResult
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleNotAppliedReasonDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleIdentity
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects

/** What `kast declared-effects check` found on the current read. */
sealed interface DeclaredEffectSetCheck {
    /** Every declared set loaded and every rule closes what the compiler leaves open, so a run applies them all. */
    data class Applicable(val result: DeclaredEffectsCheckResult) : DeclaredEffectSetCheck

    /** Every rule binds, but the compiler already proves at least one rule's answer, so that rule changes nothing. */
    data class CompilerProven(val result: DeclaredEffectsCheckResult) : DeclaredEffectSetCheck

    /**
     * The listing is whole, but a `--declared-effects` run would reject, refute, or leave open at least one rule it
     * names.
     */
    data class Rejecting(val result: DeclaredEffectsCheckResult) : DeclaredEffectSetCheck

    /** No set could be listed: the manifest failed to load, or the compiler could not be read. */
    data class Unavailable(val cause: QueryDeclaredEffectSetFailureDocument) : DeclaredEffectSetCheck
}

/**
 * Lists each set in path order with its rules in set order. A rule that binds a parameter an earlier rule already
 * binds is listed as rejected beside that earlier rule, because a run that selects both refuses them. A bound rule
 * reports its [verdicts] entry; a bound rule with no entry is unproven, because nothing read it.
 */
internal fun declaredEffectSetCheck(
    loads: List<DeclaredEffectSetLoad>,
    bindings: List<CallbackEffectRuleBinding>,
    verdicts: Map<DeclaredCallbackEffectRuleIdentity, CallbackEffectRuleVerdict>,
): DeclaredEffectSetCheck {
    val bound = bindings.filterIsInstance<CallbackEffectRuleBinding.Bound>()
    val references = bound.associate { it.declared.identity to it.rule }
    val duplicated = mutableMapOf<DeclaredCallbackEffectRuleIdentity, QueryDeclaredEffectSetFailureDocument>()
    DeclaredCallbackEffects.duplicates(bound.map { it.declared }).forEach { duplicate ->
        val failure =
            QueryDeclaredEffectSetFailureDocument.RuleTargetDuplicate(
                references.getValue(duplicate.first),
                references.getValue(duplicate.second),
            )
        duplicated.putIfAbsent(duplicate.first, failure)
        duplicated.putIfAbsent(duplicate.second, failure)
    }
    val bySet: Map<DeclaredEffectSetIdDocument, List<CallbackEffectRuleBinding>> = bindings.groupBy { it.rule.set }
    val sets = loads.map { load ->
        when (load) {
            is DeclaredEffectSetLoad.Rejected -> DeclaredEffectsCheckSetDocument.rejected(load)
            is DeclaredEffectSetLoad.Admitted ->
                DeclaredEffectsCheckSetDocument.admitted(
                    load.set,
                    bySet[load.set.id].orEmpty().map { binding ->
                        DeclaredEffectsCheckRuleDocument(binding.rule.rule, binding.document(duplicated, verdicts))
                    },
                )
        }
    }
    val result = DeclaredEffectsCheckResult.of(sets)
    val applicability = sets.map { it.applicability() }
    return when {
        applicability.any { it == RuleApplicability.REJECTING } -> DeclaredEffectSetCheck.Rejecting(result)
        applicability.any { it == RuleApplicability.COMPILER_PROVEN } -> DeclaredEffectSetCheck.CompilerProven(result)
        else -> DeclaredEffectSetCheck.Applicable(result)
    }
}

private fun CallbackEffectRuleBinding.document(
    duplicated: Map<DeclaredCallbackEffectRuleIdentity, QueryDeclaredEffectSetFailureDocument>,
    verdicts: Map<DeclaredCallbackEffectRuleIdentity, CallbackEffectRuleVerdict>,
): DeclaredEffectsCheckRuleBindingDocument =
    when (this) {
        is CallbackEffectRuleBinding.Rejected -> DeclaredEffectsCheckRuleBindingDocument.Invalid(failure)
        is CallbackEffectRuleBinding.Bound ->
            when (val failure = duplicated[declared.identity]) {
                null ->
                    (verdicts[declared.identity]
                            ?: CallbackEffectRuleVerdict.Unproven(
                                DeclaredEffectsCheckRuleNotAppliedReasonDocument.CAUSE_NOT_CLOSED
                            ))
                        .document(origin.document())
                else -> DeclaredEffectsCheckRuleBindingDocument.Invalid(failure)
            }
    }

private fun CallbackEffectRuleVerdict.document(
    origin: DeclaredEffectsCheckRuleOriginDocument,
): DeclaredEffectsCheckRuleBindingDocument =
    when (this) {
        CallbackEffectRuleVerdict.Applies -> DeclaredEffectsCheckRuleBindingDocument.Applies(origin)
        is CallbackEffectRuleVerdict.CompilerProven ->
            DeclaredEffectsCheckRuleBindingDocument.CompilerProven(origin, proof)
        CallbackEffectRuleVerdict.Contradicted -> DeclaredEffectsCheckRuleBindingDocument.Contradicted(origin)
        is CallbackEffectRuleVerdict.Unproven -> DeclaredEffectsCheckRuleBindingDocument.NotApplied(origin, reason)
    }

private fun CallbackEffectRuleOrigin.document(): DeclaredEffectsCheckRuleOriginDocument =
    when (this) {
        CallbackEffectRuleOrigin.WORKSPACE -> DeclaredEffectsCheckRuleOriginDocument.WORKSPACE
        CallbackEffectRuleOrigin.LIBRARY -> DeclaredEffectsCheckRuleOriginDocument.LIBRARY
    }

private enum class RuleApplicability {
    APPLIES,
    COMPILER_PROVEN,
    REJECTING,
}

private fun DeclaredEffectsCheckSetDocument.applicability(): RuleApplicability =
    when (this) {
        is DeclaredEffectsCheckSetDocument.Rejected -> RuleApplicability.REJECTING
        is DeclaredEffectsCheckSetDocument.Admitted ->
            rules.values.map { it.binding.applicability() }.maxOrNull() ?: RuleApplicability.APPLIES
    }

private fun DeclaredEffectsCheckRuleBindingDocument.applicability(): RuleApplicability =
    when (this) {
        is DeclaredEffectsCheckRuleBindingDocument.Applies -> RuleApplicability.APPLIES
        is DeclaredEffectsCheckRuleBindingDocument.CompilerProven -> RuleApplicability.COMPILER_PROVEN
        is DeclaredEffectsCheckRuleBindingDocument.Contradicted,
        is DeclaredEffectsCheckRuleBindingDocument.NotApplied,
        is DeclaredEffectsCheckRuleBindingDocument.Invalid -> RuleApplicability.REJECTING
    }

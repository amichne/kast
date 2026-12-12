package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.protocol.contract.CallbackEffectPackIdDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackLoad
import io.github.amichne.kast.protocol.contract.PacksCheckPackDocument
import io.github.amichne.kast.protocol.contract.PacksCheckResult
import io.github.amichne.kast.protocol.contract.PacksCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleUnprovenDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleIdentity
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects

/** What `kast packs check` found on the current read. */
sealed interface CallbackEffectPackCheck {
    /** Every declared pack loaded and every rule closes what the compiler leaves open, so a run applies them all. */
    data class Applicable(val result: PacksCheckResult) : CallbackEffectPackCheck

    /** Every rule binds, but the compiler already proves at least one rule's answer, so that rule changes nothing. */
    data class CompilerProven(val result: PacksCheckResult) : CallbackEffectPackCheck

    /** The listing is whole, but a `--packs` run would reject, refute, or leave open at least one rule it names. */
    data class Rejecting(val result: PacksCheckResult) : CallbackEffectPackCheck

    /** No pack could be listed: the manifest failed to load, or the compiler could not be read. */
    data class Unavailable(val cause: QueryCallbackEffectPackFailureDocument) : CallbackEffectPackCheck
}

/**
 * Lists each pack in path order with its rules in pack order. A rule that binds a parameter an earlier rule already
 * binds is listed as rejected beside that earlier rule, because a run that selects both refuses them. A bound rule
 * reports its [verdicts] entry; a bound rule with no entry is unproven, because nothing read it.
 */
internal fun callbackEffectPackCheck(
    loads: List<CallbackEffectPackLoad>,
    bindings: List<CallbackEffectRuleBinding>,
    verdicts: Map<DeclaredCallbackEffectRuleIdentity, CallbackEffectRuleVerdict>,
): CallbackEffectPackCheck {
    val bound = bindings.filterIsInstance<CallbackEffectRuleBinding.Bound>()
    val references = bound.associate { it.declared.identity to it.rule }
    val duplicated = mutableMapOf<DeclaredCallbackEffectRuleIdentity, QueryCallbackEffectPackFailureDocument>()
    DeclaredCallbackEffects.duplicates(bound.map { it.declared }).forEach { duplicate ->
        val failure =
            QueryCallbackEffectPackFailureDocument.RuleTargetDuplicate(
                references.getValue(duplicate.first),
                references.getValue(duplicate.second),
            )
        duplicated.putIfAbsent(duplicate.first, failure)
        duplicated.putIfAbsent(duplicate.second, failure)
    }
    val byPack: Map<CallbackEffectPackIdDocument, List<CallbackEffectRuleBinding>> = bindings.groupBy { it.rule.pack }
    val packs = loads.map { load ->
        when (load) {
            is CallbackEffectPackLoad.Rejected -> PacksCheckPackDocument.rejected(load)
            is CallbackEffectPackLoad.Admitted ->
                PacksCheckPackDocument.admitted(
                    load.pack,
                    byPack[load.pack.id].orEmpty().map { binding ->
                        PacksCheckRuleDocument(binding.rule.rule, binding.document(duplicated, verdicts))
                    },
                )
        }
    }
    val result = PacksCheckResult.of(packs)
    val applicability = packs.map { it.applicability() }
    return when {
        applicability.any { it == RuleApplicability.REJECTING } -> CallbackEffectPackCheck.Rejecting(result)
        applicability.any { it == RuleApplicability.COMPILER_PROVEN } -> CallbackEffectPackCheck.CompilerProven(result)
        else -> CallbackEffectPackCheck.Applicable(result)
    }
}

private fun CallbackEffectRuleBinding.document(
    duplicated: Map<DeclaredCallbackEffectRuleIdentity, QueryCallbackEffectPackFailureDocument>,
    verdicts: Map<DeclaredCallbackEffectRuleIdentity, CallbackEffectRuleVerdict>,
): PacksCheckRuleBindingDocument =
    when (this) {
        is CallbackEffectRuleBinding.Rejected -> PacksCheckRuleBindingDocument.Rejected(failure)
        is CallbackEffectRuleBinding.Bound ->
            when (val failure = duplicated[declared.identity]) {
                null ->
                    (verdicts[declared.identity]
                            ?: CallbackEffectRuleVerdict.Unproven(PacksCheckRuleUnprovenDocument.CAUSE_NOT_CLOSED))
                        .document(origin.document())
                else -> PacksCheckRuleBindingDocument.Rejected(failure)
            }
    }

private fun CallbackEffectRuleVerdict.document(origin: PacksCheckRuleOriginDocument): PacksCheckRuleBindingDocument =
    when (this) {
        CallbackEffectRuleVerdict.Applies -> PacksCheckRuleBindingDocument.Bound(origin)
        is CallbackEffectRuleVerdict.CompilerProven -> PacksCheckRuleBindingDocument.CompilerProven(origin, proof)
        CallbackEffectRuleVerdict.Contradicted -> PacksCheckRuleBindingDocument.Contradicted(origin)
        is CallbackEffectRuleVerdict.Unproven -> PacksCheckRuleBindingDocument.Unproven(origin, reason)
    }

private fun CallbackEffectRuleOrigin.document(): PacksCheckRuleOriginDocument =
    when (this) {
        CallbackEffectRuleOrigin.WORKSPACE -> PacksCheckRuleOriginDocument.WORKSPACE
        CallbackEffectRuleOrigin.LIBRARY -> PacksCheckRuleOriginDocument.LIBRARY
    }

private enum class RuleApplicability {
    APPLIES,
    COMPILER_PROVEN,
    REJECTING,
}

private fun PacksCheckPackDocument.applicability(): RuleApplicability =
    when (this) {
        is PacksCheckPackDocument.Rejected -> RuleApplicability.REJECTING
        is PacksCheckPackDocument.Admitted ->
            rules.values.map { it.binding.applicability() }.maxOrNull() ?: RuleApplicability.APPLIES
    }

private fun PacksCheckRuleBindingDocument.applicability(): RuleApplicability =
    when (this) {
        is PacksCheckRuleBindingDocument.Bound -> RuleApplicability.APPLIES
        is PacksCheckRuleBindingDocument.CompilerProven -> RuleApplicability.COMPILER_PROVEN
        is PacksCheckRuleBindingDocument.Contradicted,
        is PacksCheckRuleBindingDocument.Unproven,
        is PacksCheckRuleBindingDocument.Rejected -> RuleApplicability.REJECTING
    }

package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.protocol.contract.CallbackEffectPackIdDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackLoad
import io.github.amichne.kast.protocol.contract.PacksCheckPackDocument
import io.github.amichne.kast.protocol.contract.PacksCheckResult
import io.github.amichne.kast.protocol.contract.PacksCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleDocument
import io.github.amichne.kast.protocol.contract.PacksCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleIdentity
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects

/** What `kast packs check` found on the current read. */
sealed interface CallbackEffectPackCheck {
    /** Every declared pack loaded and every rule bound, so a `--packs` run applies all of them. */
    data class Applicable(val result: PacksCheckResult) : CallbackEffectPackCheck

    /** The listing is whole, but a `--packs` run would reject at least one pack or rule it names. */
    data class Rejecting(val result: PacksCheckResult) : CallbackEffectPackCheck

    /** No pack could be listed: the manifest failed to load, or the compiler could not be read. */
    data class Unavailable(val cause: QueryCallbackEffectPackFailureDocument) : CallbackEffectPackCheck
}

/**
 * Lists each pack in path order with its rules in pack order. A rule that binds a parameter an earlier rule already
 * binds is listed as rejected beside that earlier rule, because a run that selects both refuses them.
 */
internal fun callbackEffectPackCheck(
    loads: List<CallbackEffectPackLoad>,
    bindings: List<CallbackEffectRuleBinding>,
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
                        PacksCheckRuleDocument(binding.rule.rule, binding.document(duplicated))
                    },
                )
        }
    }
    val result = PacksCheckResult.of(packs)
    return if (packs.all { it.applicable() }) CallbackEffectPackCheck.Applicable(result)
    else CallbackEffectPackCheck.Rejecting(result)
}

private fun CallbackEffectRuleBinding.document(
    duplicated: Map<DeclaredCallbackEffectRuleIdentity, QueryCallbackEffectPackFailureDocument>
): PacksCheckRuleBindingDocument =
    when (this) {
        is CallbackEffectRuleBinding.Rejected -> PacksCheckRuleBindingDocument.Rejected(failure)
        is CallbackEffectRuleBinding.Bound ->
            when (val failure = duplicated[declared.identity]) {
                null -> PacksCheckRuleBindingDocument.Bound(origin.document())
                else -> PacksCheckRuleBindingDocument.Rejected(failure)
            }
    }

private fun CallbackEffectRuleOrigin.document(): PacksCheckRuleOriginDocument =
    when (this) {
        CallbackEffectRuleOrigin.WORKSPACE -> PacksCheckRuleOriginDocument.WORKSPACE
        CallbackEffectRuleOrigin.LIBRARY -> PacksCheckRuleOriginDocument.LIBRARY
    }

private fun PacksCheckPackDocument.applicable(): Boolean =
    when (this) {
        is PacksCheckPackDocument.Rejected -> false
        is PacksCheckPackDocument.Admitted ->
            rules.values.all {
                when (it.binding) {
                    is PacksCheckRuleBindingDocument.Bound -> true
                    is PacksCheckRuleBindingDocument.Rejected -> false
                }
            }
    }

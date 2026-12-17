package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackEffectInvocationDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackDigest
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackId
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackVersion
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleId
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleIdentity

/** Pack primitives were admitted by ingress with the same grammar, so a rejection here is a defect. */
internal fun QueryCallbackEffectRuleReferenceDocument.admittedRuleIdentity(): DeclaredCallbackEffectRuleIdentity =
    DeclaredCallbackEffectRuleIdentity(
        DeclaredCallbackEffectPackId.parse(pack.value).admittedOrDefect(),
        DeclaredCallbackEffectPackVersion.parse(version.value).admittedOrDefect(),
        DeclaredCallbackEffectPackDigest.parse(sha256.value).admittedOrDefect(),
        DeclaredCallbackEffectRuleId.parse(rule.value).admittedOrDefect(),
    )

private fun <Value> Refinement<Value, *>.admittedOrDefect(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("An admitted pack primitive was rejected: $failure")
    }

/** The pack grammar has no unbounded in-place count, so the in-place refinement cannot reject. */
internal fun CallbackEffectInvocationDocument.admittedInPlace(): DeclaredCallbackEffect.InPlace =
    DeclaredCallbackEffect.InPlace.of(
            when (this) {
                CallbackEffectInvocationDocument.EXACTLY_ONCE -> CallbackDependencyInvocationKind.EXACTLY_ONCE
                CallbackEffectInvocationDocument.AT_MOST_ONCE -> CallbackDependencyInvocationKind.AT_MOST_ONCE
                CallbackEffectInvocationDocument.AT_LEAST_ONCE -> CallbackDependencyInvocationKind.AT_LEAST_ONCE
                CallbackEffectInvocationDocument.UNKNOWN -> CallbackDependencyInvocationKind.UNKNOWN
            }
        )
        .admittedOrDefect()

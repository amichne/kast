package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryCandidateName
import io.github.amichne.kast.symbol.contract.fromCanonicalSignature

enum class DeclaredCallbackEffectFailure {
    INVALID_PACK_ID,
    INVALID_PACK_VERSION,
    INVALID_PACK_DIGEST,
    INVALID_RULE_ID,
    UNBOUNDED_INVOCATION,
}

/** The id a workspace set declares for itself. */
@JvmInline
value class DeclaredEffectSetId private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<DeclaredEffectSetId, DeclaredCallbackEffectFailure> =
            if (raw.matches(DECLARED_IDENTIFIER)) Refinement.Refined(DeclaredEffectSetId(raw))
            else Refinement.Rejected(DeclaredCallbackEffectFailure.INVALID_PACK_ID)
    }
}

@JvmInline
value class DeclaredEffectSetVersion private constructor(val value: Int) {
    companion object {
        fun parse(raw: Int): Refinement<DeclaredEffectSetVersion, DeclaredCallbackEffectFailure> =
            if (raw >= 1) Refinement.Refined(DeclaredEffectSetVersion(raw))
            else Refinement.Rejected(DeclaredCallbackEffectFailure.INVALID_PACK_VERSION)
    }
}

/** SHA-256 of the exact set bytes the Host admitted. */
@JvmInline
value class DeclaredEffectSetDigest private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<DeclaredEffectSetDigest, DeclaredCallbackEffectFailure> =
            if (raw.length == SHA256_HEX && raw.all { it in '0'..'9' || it in 'a'..'f' })
                Refinement.Refined(DeclaredEffectSetDigest(raw))
            else Refinement.Rejected(DeclaredCallbackEffectFailure.INVALID_PACK_DIGEST)
    }
}

@JvmInline
value class DeclaredCallbackEffectRuleId private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<DeclaredCallbackEffectRuleId, DeclaredCallbackEffectFailure> =
            if (raw.matches(DECLARED_IDENTIFIER)) Refinement.Refined(DeclaredCallbackEffectRuleId(raw))
            else Refinement.Rejected(DeclaredCallbackEffectFailure.INVALID_RULE_ID)
    }
}

/** One rule of one exact set: the set bytes, not only its name, identify the authority. */
data class DeclaredCallbackEffectRuleIdentity(
    val set: DeclaredEffectSetId,
    val version: DeclaredEffectSetVersion,
    val digest: DeclaredEffectSetDigest,
    val rule: DeclaredCallbackEffectRuleId,
)

/** What a rule declares about the bound parameter. */
sealed interface DeclaredCallbackEffect {
    /** The callable runs the parameter before it returns. A set cannot declare an unbounded count. */
    @ConsistentCopyVisibility
    data class InPlace private constructor(val invocation: CallbackDependencyInvocationKind) : DeclaredCallbackEffect {
        companion object {
            fun of(invocation: CallbackDependencyInvocationKind): Refinement<InPlace, DeclaredCallbackEffectFailure> =
                when (invocation) {
                    CallbackDependencyInvocationKind.EXACTLY_ONCE,
                    CallbackDependencyInvocationKind.AT_MOST_ONCE,
                    CallbackDependencyInvocationKind.AT_LEAST_ONCE,
                    CallbackDependencyInvocationKind.UNKNOWN -> Refinement.Refined(InPlace(invocation))
                    CallbackDependencyInvocationKind.ZERO_OR_MORE ->
                        Refinement.Rejected(DeclaredCallbackEffectFailure.UNBOUNDED_INVOCATION)
                }
        }
    }

    /**
     * Only [member] of the same owner invokes the stored callback. Keep the compiler signature so a later read can
     * filter by value arity as well as [name] before verifying the exact identity.
     */
    data class InvokedBy(val signature: CanonicalCompilerSignature.Function, val name: SymbolDiscoveryCandidateName) :
        DeclaredCallbackEffect {
        val member = CompilerSymbolIdentity.fromCanonicalSignature(signature)
    }
}

/** A rule the compiler bound to exactly one callable on the current read, keyed by that callable's identity. */
data class DeclaredCallbackEffectRule(
    val identity: DeclaredCallbackEffectRuleIdentity,
    val callable: CompilerSymbolIdentity,
    val position: ValueArgumentPosition,
    val effect: DeclaredCallbackEffect,
)

/** The bound rules one query applies; [None] is every query without `--declared-effects`. */
class DeclaredCallbackEffects
private constructor(private val rules: Map<DeclaredCallbackEffectKey, DeclaredCallbackEffectRule>) {
    val bound: Collection<DeclaredCallbackEffectRule>
        get() = rules.values

    fun find(callable: CompilerSymbolIdentity, position: ValueArgumentPosition): DeclaredCallbackEffectLookup =
        when (val rule = rules[DeclaredCallbackEffectKey(callable, position)]) {
            null -> DeclaredCallbackEffectLookup.Undeclared
            else -> DeclaredCallbackEffectLookup.Declared(rule)
        }

    companion object {
        val None = DeclaredCallbackEffects(emptyMap())

        /** Two rules on the same parameter would make the applied authority depend on order, so both are refused. */
        fun of(
            rules: List<DeclaredCallbackEffectRule>
        ): Refinement<DeclaredCallbackEffects, DeclaredCallbackEffectDuplicate> =
            when (val first = duplicates(rules).firstOrNull()) {
                null -> Refinement.Refined(DeclaredCallbackEffects(rules.associateByTo(linkedMapOf()) { it.key() }))
                else -> Refinement.Rejected(first)
            }

        /** Every rule that binds a parameter an earlier rule already binds, paired with that earlier rule, in order. */
        fun duplicates(rules: List<DeclaredCallbackEffectRule>): List<DeclaredCallbackEffectDuplicate> {
            val keyed = mutableMapOf<DeclaredCallbackEffectKey, DeclaredCallbackEffectRule>()
            return rules.mapNotNull { rule ->
                keyed.putIfAbsent(rule.key(), rule)?.let { DeclaredCallbackEffectDuplicate(it.identity, rule.identity) }
            }
        }
    }
}

data class DeclaredCallbackEffectDuplicate(
    val first: DeclaredCallbackEffectRuleIdentity,
    val second: DeclaredCallbackEffectRuleIdentity,
)

sealed interface DeclaredCallbackEffectLookup {
    data object Undeclared : DeclaredCallbackEffectLookup

    data class Declared(val rule: DeclaredCallbackEffectRule) : DeclaredCallbackEffectLookup
}

private data class DeclaredCallbackEffectKey(val callable: CompilerSymbolIdentity, val position: ValueArgumentPosition)

private fun DeclaredCallbackEffectRule.key() = DeclaredCallbackEffectKey(callable, position)

private val DECLARED_IDENTIFIER = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")
private const val SHA256_HEX = 64

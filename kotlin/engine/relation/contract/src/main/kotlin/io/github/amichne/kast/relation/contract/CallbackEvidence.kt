package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import java.util.Collections

/**
 * How Kast knows that a callback runs. The order is from the strongest class to the weakest one. The compiler or a body
 * that Kast read proves the first two. The last two are claims that Kast repeats and does not verify.
 */
enum class CallbackEvidenceClass {
    /**
     * The compiler copies the lambda into the call site, so a contract that the function also declares adds nothing.
     */
    INLINE_PARAMETER,

    /** A scan of source bodies found each invocation of the callback. */
    SCANNED_BODY,

    /** Kast reviewed the bytecode of this standard library function, and the digest of its classes matches. */
    REVIEWED_STANDARD_LIBRARY_CONTRACT,

    /**
     * The binary declares `callsInPlace` for a parameter that is not inline. The Kotlin compiler does not verify it.
     */
    ASSERTED_CONTRACT,

    /** A workspace set rule states the effect. */
    DECLARED_RULE,
}

/** The weakest class in some callback evidence, or the fact that there was none. */
sealed interface CallbackEvidenceBasis {
    /** No callback evidence contributed. */
    data object Unused : CallbackEvidenceBasis

    data class Weakest(val evidence: CallbackEvidenceClass) : CallbackEvidenceBasis
}

/** A result that needs [evidence] as well is no stronger than [evidence]. */
fun CallbackEvidenceBasis.weakestWith(evidence: CallbackEvidenceClass): CallbackEvidenceClass =
    when (this) {
        CallbackEvidenceBasis.Unused -> evidence
        is CallbackEvidenceBasis.Weakest -> maxOf(this.evidence, evidence)
    }

/** One set rule that evidence applied, with the declaration that the compiler bound it to. */
data class AppliedCallbackEffectRule(
    val rule: DeclaredCallbackEffectRuleIdentity,
    val target: CompilerGroundedSymbolEvidence,
)

/**
 * The callback evidence that a fact or an answer rests on. The weakest class and the applied rules come from one read
 * of the bindings, so evidence states [CallbackEvidenceClass.DECLARED_RULE] exactly when it names a rule.
 */
@ConsistentCopyVisibility
data class CallbackEvidence
private constructor(val basis: CallbackEvidenceBasis, val appliedRules: Set<AppliedCallbackEffectRule>) {
    /** A result that needs both operands is as weak as the weaker one, and it applied the rules of both. */
    operator fun plus(other: CallbackEvidence): CallbackEvidence =
        when (val added = other.basis) {
            CallbackEvidenceBasis.Unused -> this
            is CallbackEvidenceBasis.Weakest ->
                CallbackEvidence(
                    CallbackEvidenceBasis.Weakest(basis.weakestWith(added.evidence)),
                    Collections.unmodifiableSet(appliedRules + other.appliedRules),
                )
        }

    companion object {
        val Unused = CallbackEvidence(CallbackEvidenceBasis.Unused, emptySet())

        internal val InlineParameter = withoutRule(CallbackEvidenceClass.INLINE_PARAMETER)
        internal val ScannedBody = withoutRule(CallbackEvidenceClass.SCANNED_BODY)
        internal val ReviewedStandardLibrary = withoutRule(CallbackEvidenceClass.REVIEWED_STANDARD_LIBRARY_CONTRACT)
        internal val AssertedContract = withoutRule(CallbackEvidenceClass.ASSERTED_CONTRACT)

        internal fun declared(rule: AppliedCallbackEffectRule) =
            CallbackEvidence(CallbackEvidenceBasis.Weakest(CallbackEvidenceClass.DECLARED_RULE), setOf(rule))

        private fun withoutRule(evidence: CallbackEvidenceClass) =
            CallbackEvidence(CallbackEvidenceBasis.Weakest(evidence), emptySet())
    }
}

fun Iterable<CallbackEvidence>.combined(): CallbackEvidence = fold(CallbackEvidence.Unused, CallbackEvidence::plus)

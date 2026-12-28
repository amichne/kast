package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalWriter
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.SemanticReadIdentity

/** Content identity for the exact bounded binary class supplying the compiler contract. */
@JvmInline
value class DependencyClassDigest private constructor(val value: String) {
    companion object {
        fun parse(value: String): Refinement<DependencyClassDigest, CallbackInvocationFlowFailure> =
            if (value.length == SHA256_HEX_LENGTH && value.all { it in '0'..'9' || it in 'a'..'f' })
                Refinement.Refined(DependencyClassDigest(value))
            else Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
    }
}

enum class CallbackDependencyContractProvenance {
    /**
     * The binary declares `callsInPlace` for a parameter that is not inline. The Kotlin compiler does not verify the
     * claim against the body, so it is an assertion of the library author.
     */
    KOTLIN_BINARY_CONTRACT,

    /**
     * The binary declares `callsInPlace` for a parameter that is also inline, as `let` and `run` do. The inline
     * parameter proves the in-place run. Only the contract states the invocation count and the result effect.
     */
    KOTLIN_INLINE_BINARY_CONTRACT,

    /**
     * The binary declares the function `inline` and the parameter neither `noinline` nor `crossinline`. The compiler
     * then copies the lambda into each call site: it can run only before the function returns, any number of times.
     */
    KOTLIN_INLINE_PARAMETER,
    REVIEWED_KOTLIN_2_4_10_INT_ARRAY_FOR_EACH,
    REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH,
}

enum class CallbackDependencyInvocationKind {
    EXACTLY_ONCE,
    AT_MOST_ONCE,
    AT_LEAST_ONCE,
    UNKNOWN,
    ZERO_OR_MORE,
}

/** Who states the in-place effect: the dependency binary, or a workspace set rule the query applied. */
sealed interface CallbackDependencyContractAuthority {
    data class Binary(val classDigest: DependencyClassDigest, val provenance: CallbackDependencyContractProvenance) :
        CallbackDependencyContractAuthority

    data class DeclaredByEffectSet(val rule: DeclaredCallbackEffectRuleIdentity) : CallbackDependencyContractAuthority
}

/** Static in-place evidence for the selected dependency parameter. [authority] identifies who states it. */
@ConsistentCopyVisibility
data class CallbackDependencyContract
private constructor(
    val basis: SemanticReadIdentity,
    val occurrence: RelationOccurrence,
    val owner: RelationCallableBody,
    val target: CompilerGroundedSymbolEvidence,
    val position: ValueArgumentPosition,
    val authority: CallbackDependencyContractAuthority,
    val invocationKind: CallbackDependencyInvocationKind,
) {
    private fun admit(): Refinement<CallbackDependencyContract, CallbackInvocationFlowFailure> {
        if (occurrence.file != owner.file || !owner.range.containsValueRange(occurrence.range))
            return Refinement.Rejected(CallbackInvocationFlowFailure.INVOCATION_OUTSIDE_OWNER)
        val signature =
            target.signature as? CanonicalCompilerSignature.Function
                ?: return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
        if (position.value !in signature.valueParameters.indices)
            return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
        return when (authority) {
            is CallbackDependencyContractAuthority.Binary -> {
                val file =
                    target.file as? SymbolDiscoveryFileIdentity.External
                        ?: return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
                if (!file.url.value.startsWith("jar://") || !file.url.value.endsWith(".class"))
                    Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
                else Refinement.Refined(this)
            }
            // A set may describe a workspace callable or a library one; binding already resolved it.
            is CallbackDependencyContractAuthority.DeclaredByEffectSet -> Refinement.Refined(this)
        }
    }

    companion object {
        fun fromCompiler(
            basis: SemanticReadIdentity,
            occurrence: RelationOccurrence,
            owner: RelationCallableBody,
            target: CompilerGroundedSymbolEvidence,
            position: ValueArgumentPosition,
            classDigest: DependencyClassDigest,
            provenance: CallbackDependencyContractProvenance,
            invocationKind: CallbackDependencyInvocationKind,
        ): Refinement<CallbackDependencyContract, CallbackInvocationFlowFailure> {
            if (!provenance.admitsCompilerInvocation(invocationKind))
                return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
            return CallbackDependencyContract(
                    basis = basis,
                    occurrence = occurrence,
                    owner = owner,
                    target = target,
                    position = position,
                    authority = CallbackDependencyContractAuthority.Binary(classDigest, provenance),
                    invocationKind = invocationKind,
                )
                .admit()
        }

        /** The applied rule must name this exact callable and parameter; its effect fixes the invocation kind. */
        fun fromDeclaredEffect(
            basis: SemanticReadIdentity,
            occurrence: RelationOccurrence,
            owner: RelationCallableBody,
            target: CompilerGroundedSymbolEvidence,
            rule: DeclaredCallbackEffectRule,
        ): Refinement<CallbackDependencyContract, CallbackInvocationFlowFailure> {
            if (target.compilerIdentity != rule.callable)
                return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
            return when (val effect = rule.effect) {
                is DeclaredCallbackEffect.InPlace ->
                    CallbackDependencyContract(
                            basis = basis,
                            occurrence = occurrence,
                            owner = owner,
                            target = target,
                            position = rule.position,
                            authority = CallbackDependencyContractAuthority.DeclaredByEffectSet(rule.identity),
                            invocationKind = effect.invocation,
                        )
                        .admit()
                // A stored callback is not an in-place contract; its member edge is a different authority.
                is DeclaredCallbackEffect.InvokedBy ->
                    Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
            }
        }

        fun fromReviewedIteration(
            basis: SemanticReadIdentity,
            occurrence: RelationOccurrence,
            owner: RelationCallableBody,
            operation: ReviewedIteration,
        ): Refinement<CallbackDependencyContract, CallbackInvocationFlowFailure> =
            CallbackDependencyContract(
                    basis = basis,
                    occurrence = occurrence,
                    owner = owner,
                    target = operation.target,
                    position = operation.position,
                    authority = CallbackDependencyContractAuthority.Binary(operation.classDigest, operation.provenance),
                    invocationKind = CallbackDependencyInvocationKind.ZERO_OR_MORE,
                )
                .admit()
    }
}

/** A declared contract states one exact count; an inline parameter states only that the lambda runs in place. */
private fun CallbackDependencyContractProvenance.admitsCompilerInvocation(
    invocationKind: CallbackDependencyInvocationKind
): Boolean =
    when (this) {
        CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
        CallbackDependencyContractProvenance.KOTLIN_INLINE_BINARY_CONTRACT ->
            invocationKind != CallbackDependencyInvocationKind.ZERO_OR_MORE
        CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER ->
            invocationKind == CallbackDependencyInvocationKind.UNKNOWN
        CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_INT_ARRAY_FOR_EACH,
        CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH -> false
    }

/**
 * Value flow enters a lambda only on compiler proof that it runs in place. A declared contract can also state that the
 * call returns the lambda's result. An inline parameter proves only the in-place run, so it never carries a result
 * effect. A reviewed iteration has its own element model, and a set rule is a claim, not compiler proof.
 */
internal fun CallbackDependencyContractAuthority.admitsValueExecution(
    resultEffect: DeclaredCallbackResultEffect
): Boolean =
    when (this) {
        is CallbackDependencyContractAuthority.Binary ->
            when (provenance) {
                CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
                CallbackDependencyContractProvenance.KOTLIN_INLINE_BINARY_CONTRACT -> true
                CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER ->
                    resultEffect == DeclaredCallbackResultEffect.UNSPECIFIED
                CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_INT_ARRAY_FOR_EACH,
                CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH -> false
            }
        is CallbackDependencyContractAuthority.DeclaredByEffectSet -> false
    }

/** Whether a binary contract states the invocation count, with or without an inline parameter. */
internal fun CallbackDependencyContractAuthority.declaresInvocationCount(): Boolean =
    when (this) {
        is CallbackDependencyContractAuthority.Binary ->
            when (provenance) {
                CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
                CallbackDependencyContractProvenance.KOTLIN_INLINE_BINARY_CONTRACT -> true
                CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER,
                CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_INT_ARRAY_FOR_EACH,
                CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH -> false
            }
        is CallbackDependencyContractAuthority.DeclaredByEffectSet -> false
    }

fun CallbackDependencyContractAuthority.isReviewedIterableForEach(): Boolean =
    when (this) {
        is CallbackDependencyContractAuthority.Binary ->
            provenance == CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH
        is CallbackDependencyContractAuthority.DeclaredByEffectSet -> false
    }

/** Canonical encoding keeps the two authorities distinct, so a set contract never shares a binary identity. */
internal fun CanonicalWriter.contractAuthority(authority: CallbackDependencyContractAuthority) {
    when (authority) {
        is CallbackDependencyContractAuthority.Binary -> {
            field(authority.classDigest.value)
            field(authority.provenance.name)
        }
        is CallbackDependencyContractAuthority.DeclaredByEffectSet -> {
            field("DECLARED_BY_PACK")
            field(authority.rule.set.value)
            field(authority.rule.version.value.toString())
            field(authority.rule.digest.value)
            field(authority.rule.rule.value)
        }
    }
}

private const val SHA256_HEX_LENGTH = 64

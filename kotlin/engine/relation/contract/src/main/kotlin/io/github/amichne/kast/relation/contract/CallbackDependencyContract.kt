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
    KOTLIN_BINARY_CONTRACT,
    /**
     * The compiled callable is `inline` and the parameter is neither `noinline` nor `crossinline`. The language then
     * forbids the callable to store the lambda, so every invocation runs before the call returns, any number of times.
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

/** Who states the in-place effect: the dependency binary, or a workspace pack rule the query applied. */
sealed interface CallbackDependencyContractAuthority {
    data class Binary(val classDigest: DependencyClassDigest, val provenance: CallbackDependencyContractProvenance) :
        CallbackDependencyContractAuthority

    data class DeclaredByPack(val rule: DeclaredCallbackEffectRuleIdentity) : CallbackDependencyContractAuthority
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
            // A pack may describe a workspace callable or a library one; binding already resolved it.
            is CallbackDependencyContractAuthority.DeclaredByPack -> Refinement.Refined(this)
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
            if (
                provenance != CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT ||
                    invocationKind == CallbackDependencyInvocationKind.ZERO_OR_MORE
            )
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
        fun fromPack(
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
                            authority = CallbackDependencyContractAuthority.DeclaredByPack(rule.identity),
                            invocationKind = effect.invocation,
                        )
                        .admit()
                // A stored callback is not an in-place contract; its member edge is a different authority.
                is DeclaredCallbackEffect.InvokedBy ->
                    Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT)
            }
        }

        /** An inline parameter without a `callsInPlace` contract: in place, with no count the binary declares. */
        fun fromInlineParameter(
            basis: SemanticReadIdentity,
            occurrence: RelationOccurrence,
            owner: RelationCallableBody,
            target: CompilerGroundedSymbolEvidence,
            position: ValueArgumentPosition,
            classDigest: DependencyClassDigest,
        ): Refinement<CallbackDependencyContract, CallbackInvocationFlowFailure> =
            CallbackDependencyContract(
                    basis = basis,
                    occurrence = occurrence,
                    owner = owner,
                    target = target,
                    position = position,
                    authority =
                        CallbackDependencyContractAuthority.Binary(
                            classDigest,
                            CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER,
                        ),
                    invocationKind = CallbackDependencyInvocationKind.ZERO_OR_MORE,
                )
                .admit()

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

internal fun CallbackDependencyContractAuthority.isKotlinBinaryContract(): Boolean =
    when (this) {
        is CallbackDependencyContractAuthority.Binary ->
            provenance == CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT
        is CallbackDependencyContractAuthority.DeclaredByPack -> false
    }

fun CallbackDependencyContractAuthority.isReviewedIterableForEach(): Boolean =
    when (this) {
        is CallbackDependencyContractAuthority.Binary ->
            provenance == CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH
        is CallbackDependencyContractAuthority.DeclaredByPack -> false
    }

/** Canonical encoding keeps the two authorities distinct, so a pack contract never shares a binary identity. */
internal fun CanonicalWriter.contractAuthority(authority: CallbackDependencyContractAuthority) {
    when (authority) {
        is CallbackDependencyContractAuthority.Binary -> {
            field(authority.classDigest.value)
            field(authority.provenance.name)
        }
        is CallbackDependencyContractAuthority.DeclaredByPack -> {
            field("DECLARED_BY_PACK")
            field(authority.rule.pack.value)
            field(authority.rule.version.value.toString())
            field(authority.rule.digest.value)
            field(authority.rule.rule.value)
        }
    }
}

private const val SHA256_HEX_LENGTH = 64

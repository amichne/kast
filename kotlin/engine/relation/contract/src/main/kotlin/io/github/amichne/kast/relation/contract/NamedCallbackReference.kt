package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.evidence.read.CanonicalWriter
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence

/** Receiver application is proved by K2 at the reference creation site, independently of later invocation. */
sealed interface CallbackReferenceReceiver {
    data object Absent : CallbackReferenceReceiver

    data object Unbound : CallbackReferenceReceiver

    data class Bound(val occurrence: RelationOccurrence) : CallbackReferenceReceiver

    data class Implicit(val declaration: CompilerGroundedSymbolEvidence) : CallbackReferenceReceiver
}

data class CallbackReferenceReceivers(
    val dispatch: CallbackReferenceReceiver,
    val extension: CallbackReferenceReceiver,
)

sealed interface NamedCallbackReferenceFlow {
    data class Immutable(val flow: ImmutableCallbackInvocationFlow) : NamedCallbackReferenceFlow

    data class Supplied(val binding: CallbackArgumentBinding, val summary: CallbackParameterSummary) :
        NamedCallbackReferenceFlow

    data class ReviewedSupply(val binding: CallbackDependencyContract) : NamedCallbackReferenceFlow

    data class Direct(val binding: CallbackDirectInvocationBinding) : NamedCallbackReferenceFlow

    class Unavailable(
        cause: CallbackInvocationFlowCause,
        additionalCauses: Set<CallbackInvocationFlowCause> = emptySet(),
    ) : NamedCallbackReferenceFlow {
        val causes: Set<CallbackInvocationFlowCause> =
            java.util.Collections.unmodifiableSet((additionalCauses + cause).toSortedSet(compareBy { it.ordinal }))
        val cause: CallbackInvocationFlowCause
            get() = causes.first()

        override fun equals(other: Any?): Boolean = other is Unavailable && causes == other.causes

        override fun hashCode(): Int = causes.hashCode()
    }
}

enum class NamedCallbackReferenceFailure {
    TARGET_NOT_CALLABLE,
    BASIS_MISMATCH,
    REFERENCE_OUTSIDE_SUPPLY,
    RECEIVER_OUTSIDE_REFERENCE,
    FORMAL_MISMATCH,
    INCOMPLETE_SUMMARY,
    UNPROVEN_SUPPLY_OWNER,
}

/** A named callable value is not a named call. Its supplier and receiver context remain part of its identity. */
@ConsistentCopyVisibility
data class NamedCallbackReference
private constructor(
    val occurrence: RelationOccurrence,
    val target: RelationEndpoint.Resolved,
    val receivers: CallbackReferenceReceivers,
    val flow: NamedCallbackReferenceFlow,
) {
    val retainedBytes: Long =
        target
            .detachedTextUnits()
            .multiplyBytes(2)
            .addBytes(4096L)
            .addBytes(
                when (flow) {
                    is NamedCallbackReferenceFlow.Supplied -> flow.summary.retainedBytes
                    is NamedCallbackReferenceFlow.Immutable -> flow.flow.retainedBytes
                    is NamedCallbackReferenceFlow.ReviewedSupply ->
                        4096L.addBytes(
                            CanonicalMaterial.build {
                                    binding(CallbackBindingEvidence.DependencyContract(flow.binding))
                                }
                                .length
                                .toLong()
                                .multiplyBytes(2)
                        )
                    is NamedCallbackReferenceFlow.Direct,
                    is NamedCallbackReferenceFlow.Unavailable -> 4096L
                }
            )

    val hasStaticInvocation: Boolean
        get() =
            when (val value = flow) {
                is NamedCallbackReferenceFlow.Immutable -> value.flow.hasStaticInvocation
                is NamedCallbackReferenceFlow.Supplied -> value.summary.invocations.isNotEmpty()
                is NamedCallbackReferenceFlow.Direct -> true
                is NamedCallbackReferenceFlow.ReviewedSupply,
                is NamedCallbackReferenceFlow.Unavailable -> false
            }

    companion object {
        fun fromCompiler(
            occurrence: RelationOccurrence,
            target: RelationEndpoint.Resolved,
            receivers: CallbackReferenceReceivers,
            flow: NamedCallbackReferenceFlow,
        ): Refinement<NamedCallbackReference, NamedCallbackReferenceFailure> {
            if (target.signature !is io.github.amichne.kast.symbol.contract.CanonicalCompilerCallableSignature)
                return Refinement.Rejected(NamedCallbackReferenceFailure.TARGET_NOT_CALLABLE)
            for (receiver in listOf(receivers.dispatch, receivers.extension)) {
                if (
                    receiver is CallbackReferenceReceiver.Bound &&
                        (receiver.occurrence.file != occurrence.file ||
                            !occurrence.range.containsValueRange(receiver.occurrence.range))
                )
                    return Refinement.Rejected(NamedCallbackReferenceFailure.RECEIVER_OUTSIDE_REFERENCE)
            }
            when (val admitted = validateFlow(occurrence, target, receivers, flow)) {
                is Refinement.Refined -> Unit
                is Refinement.Rejected -> return admitted
            }
            return Refinement.Refined(NamedCallbackReference(occurrence, target, receivers, flow))
        }

        private fun validateFlow(
            occurrence: RelationOccurrence,
            target: RelationEndpoint.Resolved,
            receivers: CallbackReferenceReceivers,
            flow: NamedCallbackReferenceFlow,
        ): Refinement<Unit, NamedCallbackReferenceFailure> =
            when (flow) {
                is NamedCallbackReferenceFlow.Immutable -> validateImmutable(occurrence, target, receivers, flow)
                is NamedCallbackReferenceFlow.Supplied -> validateSupplied(occurrence, target, flow)
                is NamedCallbackReferenceFlow.ReviewedSupply -> validateReviewed(occurrence, target, flow.binding)
                is NamedCallbackReferenceFlow.Direct -> validateDirect(occurrence, target, flow.binding)
                is NamedCallbackReferenceFlow.Unavailable -> Refinement.Refined(Unit)
            }

        private fun validateImmutable(
            occurrence: RelationOccurrence,
            target: RelationEndpoint.Resolved,
            receivers: CallbackReferenceReceivers,
            flow: NamedCallbackReferenceFlow.Immutable,
        ): Refinement<Unit, NamedCallbackReferenceFailure> {
            val origin =
                flow.flow.origin as? ImmutableCallbackValueOrigin.Named
                    ?: return Refinement.Rejected(NamedCallbackReferenceFailure.REFERENCE_OUTSIDE_SUPPLY)
            if (origin.occurrence != occurrence || origin.target != target || origin.receivers != receivers)
                return Refinement.Rejected(NamedCallbackReferenceFailure.REFERENCE_OUTSIDE_SUPPLY)
            if (flow.flow.basis != target.lease.identity)
                return Refinement.Rejected(NamedCallbackReferenceFailure.BASIS_MISMATCH)
            return Refinement.Refined(Unit)
        }

        private fun validateSupplied(
            occurrence: RelationOccurrence,
            target: RelationEndpoint.Resolved,
            flow: NamedCallbackReferenceFlow.Supplied,
        ): Refinement<Unit, NamedCallbackReferenceFailure> {
            val binding = flow.binding
            if (
                binding.invocationOwner !is RelationCallableBody.Named ||
                    binding.invocationOwner.compilerIdentity != binding.invocation.enclosing.compilerIdentity
            )
                return Refinement.Rejected(NamedCallbackReferenceFailure.UNPROVEN_SUPPLY_OWNER)
            if (binding.invocation.basis != target.lease.identity)
                return Refinement.Rejected(NamedCallbackReferenceFailure.BASIS_MISMATCH)
            if (
                binding.invocation.enclosing.file != occurrence.file ||
                    !binding.invocation.range.containsValueRange(occurrence.range)
            )
                return Refinement.Rejected(NamedCallbackReferenceFailure.REFERENCE_OUTSIDE_SUPPLY)
            val formal =
                when (val result = binding.formalIdentity()) {
                    is Refinement.Refined -> result.value
                    is Refinement.Rejected -> return Refinement.Rejected(NamedCallbackReferenceFailure.FORMAL_MISMATCH)
                }
            if (flow.summary.formal != formal) return Refinement.Rejected(NamedCallbackReferenceFailure.FORMAL_MISMATCH)
            if (
                flow.summary.scan != CallbackInvocationScan.EXHAUSTIVE ||
                    flow.summary.obligations.isNotEmpty() ||
                    flow.summary.ownerBindings.isNotEmpty()
            )
                return Refinement.Rejected(NamedCallbackReferenceFailure.INCOMPLETE_SUMMARY)
            return Refinement.Refined(Unit)
        }

        private fun validateReviewed(
            occurrence: RelationOccurrence,
            target: RelationEndpoint.Resolved,
            binding: CallbackDependencyContract,
        ): Refinement<Unit, NamedCallbackReferenceFailure> {
            if (!binding.authority.isReviewedIterableForEach() || binding.owner !is RelationCallableBody.Named)
                return Refinement.Rejected(NamedCallbackReferenceFailure.UNPROVEN_SUPPLY_OWNER)
            if (binding.basis != target.lease.identity)
                return Refinement.Rejected(NamedCallbackReferenceFailure.BASIS_MISMATCH)
            if (
                binding.occurrence.file != occurrence.file ||
                    !binding.occurrence.range.containsValueRange(occurrence.range)
            )
                return Refinement.Rejected(NamedCallbackReferenceFailure.REFERENCE_OUTSIDE_SUPPLY)
            return Refinement.Refined(Unit)
        }

        private fun validateDirect(
            occurrence: RelationOccurrence,
            target: RelationEndpoint.Resolved,
            binding: CallbackDirectInvocationBinding,
        ): Refinement<Unit, NamedCallbackReferenceFailure> {
            if (binding.owner !is RelationCallableBody.Named)
                return Refinement.Rejected(NamedCallbackReferenceFailure.UNPROVEN_SUPPLY_OWNER)
            if (binding.basis != target.lease.identity)
                return Refinement.Rejected(NamedCallbackReferenceFailure.BASIS_MISMATCH)
            if (
                binding.occurrence.file != occurrence.file ||
                    !binding.occurrence.range.containsValueRange(occurrence.range)
            )
                return Refinement.Rejected(NamedCallbackReferenceFailure.REFERENCE_OUTSIDE_SUPPLY)
            return Refinement.Refined(Unit)
        }
    }
}

internal fun NamedCallbackReference.canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
    append("NAMED_REFERENCE").append('\u0000')
    append(occurrence.file.stableValue).append('\u0000')
    append(occurrence.range.toString()).append('\u0000')
    append(target.compilerIdentity.value).append('\u0000')
    append(target.file.stableValue).append('\u0000')
    append(target.range.toString()).append('\u0000')
    append(receivers.dispatch.canonicalProjection()).append('\u0000')
    append(receivers.extension.canonicalProjection()).append('\u0000')
    when (val value = flow) {
        is NamedCallbackReferenceFlow.ReviewedSupply ->
            binding(CallbackBindingEvidence.DependencyContract(value.binding))
        is NamedCallbackReferenceFlow.Immutable -> append(value.flow.canonicalProjection())
        is NamedCallbackReferenceFlow.Supplied -> appendSupply(value)
        is NamedCallbackReferenceFlow.Direct ->
            append("DIRECT:${value.binding.occurrence}:${value.binding.owner.compilerIdentity.value}")
        is NamedCallbackReferenceFlow.Unavailable -> append("UNAVAILABLE:${value.causes.joinToString { it.name }}")
    }
}

private fun CanonicalWriter.appendSupply(value: NamedCallbackReferenceFlow.Supplied) {
    append("SUPPLIED").append('\u0000')
    append(value.binding.invocation.enclosing.compilerIdentity.value).append('\u0000')
    append(value.binding.invocation.range.toString()).append('\u0000')
    append(value.binding.position.value.toString()).append('\u0000')
    append(value.summary.formal.canonicalProjection()).append('\u0000')
    value.summary.invocations.forEachIndexed { index, invocation ->
        if (index > 0) append('\u0000')
        append(invocation.canonicalProjection())
    }
    append('\u0000')
    when (val forwarding = value.summary.forwarding) {
        CallbackForwardingEvidence.InvocationRoutes -> append("INVOCATION_ROUTES")
        is CallbackForwardingEvidence.ExhaustedGraph ->
            forwarding.graph.forwardings.forEachIndexed { index, edge ->
                if (index > 0) append('\u0000')
                append(edge.canonicalProjection())
            }
    }
}

internal fun CallbackReferenceReceiver.canonicalProjection(): String =
    when (this) {
        CallbackReferenceReceiver.Absent -> "ABSENT"
        CallbackReferenceReceiver.Unbound -> "UNBOUND"
        is CallbackReferenceReceiver.Bound -> "BOUND:${occurrence.file.stableValue}:${occurrence.range}"
        is CallbackReferenceReceiver.Implicit ->
            "IMPLICIT:${declaration.file.stableValue}:${declaration.range}:${declaration.compilerIdentity.value}"
    }

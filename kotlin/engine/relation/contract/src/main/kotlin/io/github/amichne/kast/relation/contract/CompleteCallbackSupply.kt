package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.kernel.Refinement

/** One compiler-selected argument/default at one call, independent of source-wide use exhaustion. */
class CompleteCallbackSupply
private constructor(
    val supplier: CallbackParameterSupplier,
    val summary: CallbackParameterSummary,
) {
    val retainedBytes = supplier.retainedBytes.addBytes(summary.retainedBytes)

    companion object {
        fun fromCompiler(
            supplier: CallbackParameterSupplier,
            summary: CallbackParameterSummary,
        ): Refinement<CompleteCallbackSupply, ImmutableCallbackInvocationFlowFailure> =
            when (
                val admitted =
                    ImmutableCallbackInvocationUse.Supplied(supplier, summary).admitSupplied(supplier.value.source)
            ) {
                is Refinement.Refined -> Refinement.Refined(CompleteCallbackSupply(supplier, summary))
                is Refinement.Rejected -> admitted
            }
    }
}

internal fun CompleteCallbackSupply.canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
    utf16Field("CALLBACK_SUPPLY")
    utf16Field(supplier.canonicalProjection())
    utf16Field(summary.formal.canonicalProjection())
    utf16Field(summary.invocations.size.toString())
    summary.invocations.forEach { utf16Field(it.canonicalProjection()) }
    when (val proof = summary.forwarding) {
        CallbackForwardingEvidence.InvocationRoutes -> utf16Field("INVOCATION_ROUTES")
        is CallbackForwardingEvidence.ExhaustedGraph -> {
            utf16Field("EXHAUSTED_GRAPH")
            utf16Field(proof.graph.root.canonicalProjection())
            utf16Field(proof.graph.formals.size.toString())
            proof.graph.formals.forEach { utf16Field(it.canonicalProjection()) }
            utf16Field(proof.graph.forwardings.size.toString())
            proof.graph.forwardings.forEach { utf16Field(it.canonicalProjection()) }
        }
    }
}

enum class CompleteCallbackSuppliesFailure {
    EMPTY,
    DUPLICATE,
    INVOCATION_MISMATCH,
    FORMAL_INVENTORY_MISMATCH,
}

/** All selected callback values at a single call are retained atomically. */
class CompleteCallbackSupplies
private constructor(val values: List<CompleteCallbackSupply>, val formals: List<CallbackParameterIdentity>) {
    val retainedBytes = values.fold(4096L) { bytes, value -> bytes.addBytes(value.retainedBytes) }

    companion object {
        fun fromCompiler(
            values: List<CompleteCallbackSupply>,
            formals: List<CallbackParameterIdentity>,
        ): Refinement<CompleteCallbackSupplies, CompleteCallbackSuppliesFailure> {
            if (values.isEmpty() || formals.isEmpty()) return Refinement.Rejected(CompleteCallbackSuppliesFailure.EMPTY)
            if (formals.distinct().size != formals.size || values.map { it.supplier.formal }.toSet() != formals.toSet())
                return Refinement.Rejected(CompleteCallbackSuppliesFailure.FORMAL_INVENTORY_MISMATCH)
            val invocation = values.first().supplier.binding.invocation
            if (values.any { it.supplier.binding.invocation != invocation })
                return Refinement.Rejected(CompleteCallbackSuppliesFailure.INVOCATION_MISMATCH)
            if (values.map { it.canonicalProjection() }.distinct().size != values.size)
                return Refinement.Rejected(CompleteCallbackSuppliesFailure.DUPLICATE)
            return Refinement.Refined(
                CompleteCallbackSupplies(
                    java.util.Collections.unmodifiableList(values.toList()),
                    java.util.Collections.unmodifiableList(formals.toList()),
                )
            )
        }
    }
}

internal fun CompleteCallbackSupplies.canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
    utf16Field("CALLBACK_SUPPLIES")
    utf16Field(formals.size.toString())
    formals.forEach { utf16Field(it.canonicalProjection()) }
    utf16Field(values.size.toString())
    values.forEach { utf16Field(it.canonicalProjection()) }
}

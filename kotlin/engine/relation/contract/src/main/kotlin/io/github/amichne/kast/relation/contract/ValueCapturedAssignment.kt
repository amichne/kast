package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange

/**
 * One direct write to a resolved outer local. The producer executes in the selected anonymous body. Its result becomes
 * an outer definition only after normal completion of this exact in-place call.
 */
@ConsistentCopyVisibility
data class ValueCapturedAssignment
private constructor(
    val declaration: ExactDeclarationTextRange,
    val assignment: ExactDeclarationTextRange,
    val producer: ValueInvocation,
    val binding: DeclaredCallbackValueBinding,
) : ValueTransferEvidence, ValueLocalVersion.Origin {
    val occurrence: ExactDeclarationTextRange
        get() = binding.contract.occurrence.range

    val execution: ValueExecutionOwner
        get() = ValueExecutionOwner.declaration(producer.enclosing)

    internal fun admitsAssignment(source: ValueSite, target: ValueSite, kind: ValueTransferKind): Boolean {
        val version = target.localVersion
        if (kind != ValueTransferKind.LOCAL_BINDING || target.role != ValueRole.LocalBinding) return false
        if (version !is ValueLocalVersion.Defined || version.origin != this) return false
        if (source.executionOwner != producer.executionOwner || source.range != producer.range) return false
        return source.role == ValueRole.ExpressionResult &&
            source.valuePath == target.valuePath &&
            source.callStack == target.callStack &&
            source.conditions == target.conditions
    }

    internal val storageBytes: Long
        get() =
            binding.retainedBytes
                .addBytes(4096L)
                .addBytes(producer.enclosing.detachedTextUnits().multiplyBytes(2))
                .addBytes(producer.callable.detachedTextUnits().multiplyBytes(2))

    companion object {
        /**
         * K2 resolves the write and RHS in a complete write inventory. The native boundary proves the single
         * unconditional statement and the invocation's position in the declaration block.
         */
        fun fromCompiler(
            declaration: ExactDeclarationTextRange,
            assignment: ExactDeclarationTextRange,
            producer: ValueInvocation,
        ): Refinement<ValueCapturedAssignment, ValueTransferFailure> {
            val context = producer.executionOwner.context
            if (context !is ValueExecutionContext.DeclaredCallback) return mismatch()
            val binding = context.binding
            if (!binding.contract.isExactlyOnceScope()) return mismatch()
            if (!producer.enclosing.range.containsValueRange(declaration)) return mismatch()
            if (declaration.endExclusive > binding.contract.occurrence.range.startInclusive) return mismatch()
            if (!binding.body.range.containsValueRange(assignment)) return mismatch()
            if (
                assignment.startInclusive >= producer.range.startInclusive ||
                    assignment.endExclusive != producer.range.endExclusive ||
                    producer.operation !is ValueInvocationOperation.Function
            )
                return mismatch()
            return Refinement.Refined(ValueCapturedAssignment(declaration, assignment, producer, binding))
        }

        private fun mismatch() = Refinement.Rejected(ValueTransferFailure.EVIDENCE_MISMATCH)
    }
}

private fun CallbackDependencyContract.isExactlyOnceScope(): Boolean {
    if (
        authority !is CallbackDependencyContractAuthority.Binary ||
            authority.provenance != CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT ||
            invocationKind != CallbackDependencyInvocationKind.EXACTLY_ONCE
    )
        return false
    return when (val selected = ReviewedLibraryCallable.admit(target, position)) {
        is Refinement.Refined -> selected.value.operation in CAPTURE_SCOPE_FUNCTIONS
        is Refinement.Rejected -> false
    }
}

private val CAPTURE_SCOPE_FUNCTIONS =
    setOf(
        ReviewedLibraryOperation.RUN_TOP_LEVEL,
        ReviewedLibraryOperation.RUN_RECEIVER,
        ReviewedLibraryOperation.LET,
        ReviewedLibraryOperation.ALSO,
        ReviewedLibraryOperation.APPLY,
        ReviewedLibraryOperation.WITH,
    )

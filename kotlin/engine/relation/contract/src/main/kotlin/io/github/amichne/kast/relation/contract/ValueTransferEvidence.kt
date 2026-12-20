package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange

private const val MAX_CATCH_BRANCHES = 1024

@JvmInline
value class ValueCatchBranchIndex private constructor(val value: Int) {
    companion object {
        fun parse(value: Int): Refinement<ValueCatchBranchIndex, ValueTransferFailure> =
            if (value in 0 until MAX_CATCH_BRANCHES) Refinement.Refined(ValueCatchBranchIndex(value))
            else Refinement.Rejected(ValueTransferFailure.EVIDENCE_MISMATCH)
    }
}

sealed interface ValueTryBranchAlternative {
    data object TryBody : ValueTryBranchAlternative

    data class CatchBody(val index: ValueCatchBranchIndex) : ValueTryBranchAlternative
}

/** Branch evidence is conditional on normal completion, never runtime reachability proof. */
sealed interface ValueTransferEvidence {
    data object Direct : ValueTransferEvidence

    @ConsistentCopyVisibility
    data class NormalBranchResult
    private constructor(
        val tryRange: ExactDeclarationTextRange,
        val branchRange: ExactDeclarationTextRange,
        val alternative: ValueTryBranchAlternative,
    ) : ValueTransferEvidence {
        companion object {
            /** The native boundary confirms final position, compiler type and absence of finally. */
            fun fromCompiler(
                tryRange: ExactDeclarationTextRange,
                branchRange: ExactDeclarationTextRange,
                alternative: ValueTryBranchAlternative,
            ): Refinement<NormalBranchResult, ValueTransferFailure> =
                if (
                    tryRange.startInclusive < branchRange.startInclusive &&
                        branchRange.endExclusive <= tryRange.endExclusive
                )
                    Refinement.Refined(NormalBranchResult(tryRange, branchRange, alternative))
                else Refinement.Rejected(ValueTransferFailure.EVIDENCE_MISMATCH)
        }
    }

    fun admits(source: ValueSite, target: ValueSite, kind: ValueTransferKind): Boolean {
        val version = target.localVersion
        if (version is ValueLocalVersion.Defined && version.origin is ValueCapturedAssignment) {
            if (target.role == ValueRole.LocalBinding && this != version.origin) return false
            if (target.role == ValueRole.LocalRead && this != Direct) return false
        }
        return when (this) {
            Direct -> admitsDirect(source, target, kind)
            is ValueCapturedAssignment -> admitsAssignment(source, target, kind)
            is ValueStringContent -> admitsContent(source, target, kind)
            is ValueJavaIntDivision -> admitsDivision(source, target, kind)
            is ValueIntArithmetic -> admitsArithmetic(source, target, kind)
            is ValueSourceTransfer -> admitsSource(source, target, kind)
            is ValueLoopTransfer -> admitsLoop(source, target, kind)
            is NormalBranchResult -> admitsNormal(source, target, kind)
        }
    }

    val retainedBytes: Long
        get() =
            when (this) {
                Direct -> 0L
                is ValueCapturedAssignment -> storageBytes
                is ValueStringContent -> 256L
                is ValueJavaIntDivision -> storageBytes
                is ValueIntArithmetic -> storageBytes
                is ValueSourceTransfer -> sourceEvidenceStorageBytes(operation)
                is ValueLoopTransfer -> storageBytes()
                is NormalBranchResult -> 4096L
            }
}

private fun admitsDirect(source: ValueSite, target: ValueSite, kind: ValueTransferKind): Boolean =
    admitsDirectKind(kind) &&
        source.admitsDirectLoop(target, kind) &&
        (kind != ValueTransferKind.CAST_RESULT || source.conditions.admits(source, target, kind)) &&
        (kind != ValueTransferKind.LOCAL_READ || source.localVersion.admitsRead(source, target)) &&
        target.localVersion.admitsDirectTarget(source, kind) &&
        source.valuePath == target.valuePath &&
        source.callStack == target.callStack &&
        admitsDirectOwner(source, target, kind)

private fun ValueLocalVersion.admitsDirectTarget(source: ValueSite, kind: ValueTransferKind): Boolean =
    when (this) {
        ValueLocalVersion.Unversioned -> true
        is ValueLocalVersion.Defined ->
            when (origin) {
                ValueLocalVersion.Origin.StraightLine ->
                    kind == ValueTransferKind.LOCAL_BINDING && rhs.containsValueRange(source.range)
                is ValueCapturedAssignment -> kind == ValueTransferKind.LOCAL_READ
            }
    }

private fun admitsDirectOwner(source: ValueSite, target: ValueSite, kind: ValueTransferKind): Boolean =
    source.executionOwner == target.executionOwner ||
        (kind == ValueTransferKind.LOCAL_READ &&
            source.role.hasReferenceReads() &&
            source.localVersion == ValueLocalVersion.Unversioned &&
            target.role == ValueRole.LocalRead &&
            source.identity.owner == target.identity.owner &&
            source.executionOwner.context == ValueExecutionContext.Declaration &&
            target.executionOwner.capturesFrom(source.executionOwner))

/** A captured read enters only a callback whose proved execution is rooted in the reading declaration. */
private fun ValueExecutionOwner.capturesFrom(declaration: ValueExecutionOwner): Boolean =
    when (val execution = context) {
        ValueExecutionContext.Declaration -> false
        is ValueExecutionContext.Callback -> true
        // Both bindings are admitted only beneath the enclosing named declaration's exact occurrence.
        is ValueExecutionContext.DeclaredCallback ->
            execution.binding.enclosing.valueIdentity == declaration.enclosing.valueIdentity
        is ValueExecutionContext.ReviewedCallback ->
            execution.binding.enclosing.valueIdentity == declaration.enclosing.valueIdentity
    }

private fun ValueTransferEvidence.NormalBranchResult.admitsNormal(
    source: ValueSite,
    target: ValueSite,
    kind: ValueTransferKind,
): Boolean =
    kind == ValueTransferKind.BRANCH_ALTERNATIVE &&
        (source.role == ValueRole.ExpressionResult || source.role == ValueRole.LocalRead) &&
        source.identity.owner == target.identity.owner &&
        source.executionOwner == target.executionOwner &&
        source.valuePath == target.valuePath &&
        source.callStack == target.callStack &&
        target.range == tryRange &&
        source.range.startInclusive >= branchRange.startInclusive &&
        source.range.endExclusive <= branchRange.endExclusive

private val SOURCE_TRANSFER_KINDS =
    setOf(
        ValueTransferKind.SOURCE_CALL_ENTRY,
        ValueTransferKind.SOURCE_CALL_RETURN,
        ValueTransferKind.FIELD_READ,
        ValueTransferKind.CONSTRUCTOR_FIELD,
    )

private fun admitsDirectKind(kind: ValueTransferKind): Boolean =
    kind != ValueTransferKind.STRING_CONTENT &&
        kind != ValueTransferKind.PRIMITIVE_DERIVATION &&
        kind !in SOURCE_TRANSFER_KINDS

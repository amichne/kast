package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange

/** Snapshot-local reaching definitions, not compiler SSA identifiers or runtime reachability claims. */
sealed interface ValueLocalVersion {
    data object Unversioned : ValueLocalVersion

    sealed interface Origin {
        data object StraightLine : Origin
    }

    /** Captured reads retain the occurrence which made this definition visible to the enclosing execution. */
    val readVersion: ValueLocalVersion
        get() = if (this is Defined && origin is ValueCapturedAssignment) this else Unversioned

    @ConsistentCopyVisibility
    data class Defined
    private constructor(
        val execution: ValueExecutionOwner,
        val declaration: ExactDeclarationTextRange,
        val block: ExactDeclarationTextRange,
        val definition: ExactDeclarationTextRange,
        val rhs: ExactDeclarationTextRange,
        val end: End,
        val origin: Origin,
    ) : ValueLocalVersion {
        val bindingEvidence: ValueTransferEvidence
            get() =
                when (origin) {
                    Origin.StraightLine -> ValueTransferEvidence.Direct
                    is ValueCapturedAssignment -> origin
                }

        private val completion: ExactDeclarationTextRange
            get() =
                when (origin) {
                    Origin.StraightLine -> definition
                    is ValueCapturedAssignment -> origin.occurrence
                }

        fun admitsRead(range: ExactDeclarationTextRange): Boolean =
            range.startInclusive >= completion.endExclusive &&
                when (val limit = end) {
                    is End.NextWrite ->
                        range.endExclusive <= limit.range.startInclusive || limit.rhs.containsValueRange(range)
                    is End.CapturedWrite -> limit.admitsPriorRead(range)
                    is End.BlockEnd -> range.endExclusive <= limit.range.endExclusive
                }

        private fun admitsEnd(): Boolean =
            when (val limit = end) {
                is End.BlockEnd -> limit.range == block
                is End.NextWrite ->
                    block.containsValueRange(limit.range) &&
                        completion.endExclusive <= limit.range.startInclusive &&
                        limit.range.containsValueRange(limit.rhs)
                is End.CapturedWrite ->
                    limit.write.execution == execution &&
                        limit.write.declaration == declaration &&
                        block.containsValueRange(limit.range) &&
                        completion.endExclusive <= limit.range.startInclusive
            }

        private fun admit(): Refinement<Defined, ValueSiteFailure> =
            when {
                execution.context != ValueExecutionContext.Declaration ->
                    Refinement.Rejected(ValueSiteFailure.EXECUTION_OWNER_MISMATCH)
                !execution.range.containsValueRange(block) ||
                    !block.containsValueRange(declaration) ||
                    !block.containsValueRange(completion) ||
                    !definition.containsValueRange(rhs) ||
                    definition != declaration && declaration.endExclusive > definition.startInclusive ||
                    !admitsEnd() -> Refinement.Rejected(ValueSiteFailure.ANCHOR_OUTSIDE_OWNER)
                else -> Refinement.Refined(this)
            }

        companion object {
            /** Native resolution proves the binding and the complete straight-line write inventory. */
            fun fromCompiler(
                execution: ValueExecutionOwner,
                declaration: ExactDeclarationTextRange,
                block: ExactDeclarationTextRange,
                definition: ExactDeclarationTextRange,
                rhs: ExactDeclarationTextRange,
                end: End,
            ): Refinement<Defined, ValueSiteFailure> =
                Defined(
                        execution = execution,
                        declaration = declaration,
                        block = block,
                        definition = definition,
                        rhs = rhs,
                        end = end,
                        origin = Origin.StraightLine,
                    )
                    .admit()

            fun fromCapturedAssignment(
                execution: ValueExecutionOwner,
                block: ExactDeclarationTextRange,
                write: ValueCapturedAssignment,
                end: End,
            ): Refinement<Defined, ValueSiteFailure> =
                if (execution != write.execution) Refinement.Rejected(ValueSiteFailure.EXECUTION_OWNER_MISMATCH)
                else
                    Defined(
                            execution = execution,
                            declaration = write.declaration,
                            block = block,
                            definition = write.assignment,
                            rhs = write.producer.range,
                            end = end,
                            origin = write,
                        )
                        .admit()
        }
    }

    sealed interface End {
        val range: ExactDeclarationTextRange

        data class NextWrite(override val range: ExactDeclarationTextRange, val rhs: ExactDeclarationTextRange) : End

        data class CapturedWrite(val write: ValueCapturedAssignment) : End {
            override val range: ExactDeclarationTextRange
                get() = write.occurrence

            /** Receiver and ordinary argument evaluation precede the in-place body, even for named arguments. */
            internal fun admitsPriorRead(read: ExactDeclarationTextRange): Boolean {
                if (read.endExclusive <= range.startInclusive) return true
                val body = write.binding.body.range
                return range.containsValueRange(read) &&
                    (read.endExclusive <= body.startInclusive || read.startInclusive >= body.endExclusive)
            }
        }

        data class BlockEnd(override val range: ExactDeclarationTextRange) : End
    }
}

internal fun ValueLocalVersion.admitsSite(
    role: ValueRole,
    range: ExactDeclarationTextRange,
    execution: ValueExecutionOwner,
): Boolean =
    when (this) {
        ValueLocalVersion.Unversioned -> true
        is ValueLocalVersion.Defined ->
            this.execution == execution &&
                (role == ValueRole.LocalBinding && definition == range ||
                    role == ValueRole.LocalRead && origin is ValueCapturedAssignment && admitsRead(range))
    }

internal fun ValueLocalVersion.admitsRead(source: ValueSite, target: ValueSite): Boolean =
    target.localVersion == readVersion &&
        when (this) {
            ValueLocalVersion.Unversioned -> true
            is ValueLocalVersion.Defined ->
                execution == source.executionOwner && execution == target.executionOwner && admitsRead(target.range)
        }

internal fun ValueLocalVersion.admitsConditions(conditions: ValueConditions): Boolean =
    this !is ValueLocalVersion.Defined ||
        conditions.facts.none { fact ->
            fact is ValueCondition.StableLocal &&
                fact.version != this &&
                fact.version.execution == execution &&
                fact.version.declaration == declaration
        }

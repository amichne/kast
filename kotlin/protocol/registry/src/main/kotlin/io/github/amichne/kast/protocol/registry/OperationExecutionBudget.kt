package io.github.amichne.kast.protocol.registry

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.WorkspacePreparationBudget

/** Process deadlines, distinct from semantic work-unit budgets and release performance gates. */
enum class OperationExecutionBudget(operationMillis: Long) {
    SEMANTIC_READ(60_000);

    val operation: ElapsedTimeLimitMillis = limit(operationMillis)

    companion object {
        val LOCAL_QUALIFICATION: ElapsedTimeLimitMillis = limit(10_000)
        val WORKSPACE_READINESS: ElapsedTimeLimitMillis = WorkspacePreparationBudget.limit

        /** Every public operation has one exhaustive process budget authority. */
        fun forOperation(operation: CanonicalOperation): OperationExecutionBudget =
            when (operation) {
                CanonicalOperation.WORKSPACE_LIFECYCLE,
                CanonicalOperation.SOURCE_READ,
                CanonicalOperation.QUERY_RUN,
                CanonicalOperation.DIAGNOSTIC_CHECK,
                CanonicalOperation.DECLARED_EFFECTS_CHECK,
                CanonicalOperation.CALL_REPLACEMENT_PLAN,
                CanonicalOperation.INSPECTION_RUN,
                CanonicalOperation.CHANGE,
                CanonicalOperation.CHANGE_PLAN,
                CanonicalOperation.CHANGE_APPLY,
                CanonicalOperation.CHANGE_RECOVER,
                CanonicalOperation.CHANGE_RESTORE,
                CanonicalOperation.CHANGE_CLEANUP -> SEMANTIC_READ
            }
    }
}

private fun limit(milliseconds: Long): ElapsedTimeLimitMillis =
    when (val admission = ElapsedTimeLimitMillis.parse(milliseconds)) {
        is Refinement.Refined -> admission.value
        is Refinement.Rejected -> error("Invalid canonical operation deadline")
    }

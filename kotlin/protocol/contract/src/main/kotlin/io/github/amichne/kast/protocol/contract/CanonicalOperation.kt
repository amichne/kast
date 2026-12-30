package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.OperationId
import io.github.amichne.kast.kernel.Refinement

/** The complete and only public operation identity set. */
enum class CanonicalOperation(val id: OperationId) {
    WORKSPACE_LIFECYCLE(canonicalOperationId("workspace.lifecycle")),
    QUERY_RUN(canonicalOperationId("query.run")),
    SOURCE_READ(canonicalOperationId("source.read")),
    DIAGNOSTIC_CHECK(canonicalOperationId("diagnostic.check")),
    DECLARED_EFFECTS_CHECK(canonicalOperationId("declared-effects.check")),
    CALL_REPLACEMENT_PLAN(canonicalOperationId("call-replacement.plan")),
    INSPECTION_RUN(canonicalOperationId("inspection.run")),
    CHANGE(canonicalOperationId("change.run")),
    CHANGE_PLAN(canonicalOperationId("change.plan")),
    CHANGE_APPLY(canonicalOperationId("change.apply")),
    CHANGE_RECOVER(canonicalOperationId("change.recover")),
    CHANGE_RESTORE(canonicalOperationId("change.restore")),
    CHANGE_CLEANUP(canonicalOperationId("change.cleanup"));

    companion object {
        private val byId: Map<OperationId, CanonicalOperation> = entries.associateBy { it.id }

        /**
         * Resolves a refined permanent identity against the closed public operation set.
         *
         * Unknown identities remain [CanonicalOperationResolution.Unknown] and cannot acquire canonical operation
         * authority.
         */
        fun resolve(id: OperationId): CanonicalOperationResolution =
            byId[id]?.let(CanonicalOperationResolution::Known) ?: CanonicalOperationResolution.Unknown(id)
    }
}

sealed interface CanonicalOperationResolution {
    data class Known(val operation: CanonicalOperation) : CanonicalOperationResolution

    data class Unknown(val id: OperationId) : CanonicalOperationResolution
}

private fun canonicalOperationId(literal: String): OperationId =
    when (val refined = OperationId.parse(literal)) {
        is Refinement.Refined -> refined.value
        is Refinement.Rejected -> error("Invalid canonical operation literal: ${refined.failure}")
    }

package io.github.amichne.kast.evidence.contract

import io.github.amichne.kast.kernel.Refinement

/** How a started edit ended when neither a receipt nor a rollback record ends it. */
enum class EditResolution {
    /**
     * The journal has no preimage of the edit. The preimage is durable before the first write, so nothing was written.
     */
    NOT_WRITTEN,
    /** The file already held the original. This says nothing about who put it there. */
    ORIGINAL_PRESENT,
    ORIGINAL_WRITTEN,
    CONTENT_KEPT,
}

/** The journal state that a resolution was decided on. A later journal state makes the resolution void. */
sealed interface EditCheckpoint {
    data object Claimed : EditCheckpoint

    data class Recorded(val digest: MutationRecoveryRecordDigest) : EditCheckpoint
}

/** Started edits that nothing has ended. Each one keeps its workspace from settlement. */
sealed interface UnfinishedEdits {
    data class Listed(val edits: List<MutationPlanBinding>) : UnfinishedEdits

    data class Rejected(val failure: MutationRecoveryEvidenceFailure) : UnfinishedEdits
}

/** What the records say about one edit that started. */
sealed interface StartedEditState {
    /** Nothing ended the edit. [EditResolutionStore.unfinished] lists exactly these edits. */
    data object Unfinished : StartedEditState

    /** A receipt proves the new text that the edit left in its file. */
    data object Completed : StartedEditState

    data object RolledBack : StartedEditState

    data class Resolved(val resolution: EditResolution) : StartedEditState

    data class Rejected(val failure: MutationRecoveryEvidenceFailure) : StartedEditState
}

interface EditResolutionStore {
    fun unfinished(): UnfinishedEdits

    /** The caller knows that the edit [binding] started, and that its grant was not withheld. */
    fun stateOf(binding: MutationPlanBinding): StartedEditState

    /**
     * Ends the edit [binding] if its journal still has the state [checkpoint]. Another state is a
     * [MutationRecoveryEvidenceFailure.PRIOR_STATE_MISMATCH]. A newer resolution of the same edit replaces the earlier
     * one.
     */
    fun resolve(
        binding: MutationPlanBinding,
        checkpoint: EditCheckpoint,
        resolution: EditResolution,
    ): Refinement<Unit, MutationRecoveryEvidenceFailure>
}

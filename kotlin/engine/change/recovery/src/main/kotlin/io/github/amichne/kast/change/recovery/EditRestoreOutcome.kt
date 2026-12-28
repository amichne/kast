package io.github.amichne.kast.change.recovery

import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceFailure
import io.github.amichne.kast.evidence.contract.RecoverySourcePath

/** The decision of the user about a file whose content Kast does not know. */
sealed interface ChangedFileDecision {
    data object None : ChangedFileDecision

    data class Keep(val file: RecoverySourcePath) : ChangedFileDecision

    data class Overwrite(val file: RecoverySourcePath) : ChangedFileDecision
}

/** Content that the stored original can replace without a loss, or that the user agreed to lose. */
enum class ReplacedContent {
    EDITED,
    PARTIAL,
    OTHER,
}

enum class UnknownContent {
    OTHER,
    MISSING,
}

sealed interface EditRestoreOutcome {
    /** The edit has an end in the durable record, and the workspace no longer waits for it. */
    sealed interface Ended : EditRestoreOutcome

    /** The edit stopped before its first write. */
    data object NotWritten : Ended

    /** The file held the original already. */
    data object OriginalPresent : Ended

    /**
     * An earlier restore ended this edit. The file was not read, because later changes to it are no part of the edit.
     */
    data object RestoredBefore : Ended

    data class Restored(val replaced: ReplacedContent) : Ended

    data object ContentKept : Ended

    /** The edit stays as it was. A later restore can end it. */
    sealed interface Refused : EditRestoreOutcome

    data class FileNotInEdit(val file: RecoverySourcePath) : Refused

    /** [original] lets the user compare the texts before the decision. */
    class DecisionRequired(val found: UnknownContent, val original: ByteArray) : Refused

    /** A file that is not there cannot be written again. */
    data object OverwriteWithoutFile : Refused

    data class FileUnavailable(val reason: EditFileUnavailability) : Refused

    /** The write or its check failed. The file can hold the original, its earlier content or a part. */
    data object WriteUnconfirmed : Refused

    data class RecordUnavailable(val failure: MutationRecoveryEvidenceFailure) : Refused
}

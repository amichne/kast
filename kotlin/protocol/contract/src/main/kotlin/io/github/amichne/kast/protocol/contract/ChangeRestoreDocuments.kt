@file:OptIn(ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.CapabilityMarker
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/** `change.restore` ends one started edit: its original goes back into the file, or the file keeps what it holds. */
@Serializable
data class ChangeRestoreRequest(
    val edit: ChangeRestoreTargetDocument,
    val changed: ChangeRestoreDecisionDocument,
) : OperationRequest

@Serializable
@JsonClassDiscriminator("type")
sealed interface ChangeRestoreTargetDocument {
    /** The one edit that has no end yet. */
    @Serializable @SerialName("UNFINISHED") data object Unfinished : ChangeRestoreTargetDocument

    @Serializable
    @SerialName("EDIT")
    data class Edit(@SerialName("plan_identity") val planIdentity: ProtocolText) : ChangeRestoreTargetDocument
}

/** What to do with a file that holds neither the original nor text of the edit. Each path is absolute. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface ChangeRestoreDecisionDocument {
    /** Write nothing, and give the original to compare. */
    @Serializable @SerialName("ASK") data object Ask : ChangeRestoreDecisionDocument

    @Serializable
    @SerialName("KEEP")
    data class Keep(@Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText) :
        ChangeRestoreDecisionDocument

    @Serializable
    @SerialName("OVERWRITE")
    data class Overwrite(@Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText) :
        ChangeRestoreDecisionDocument
}

@Serializable
@JsonClassDiscriminator("type")
sealed interface ChangeRestoreResult : OperationResult {
    @Serializable @SerialName("NOTHING_UNFINISHED") data object NothingUnfinished : ChangeRestoreResult

    /** The edit stopped before its first write. */
    @Serializable @SerialName("NOT_WRITTEN") data class NotWritten(val edit: ChangeRestoreEdit) : ChangeRestoreResult

    /** The file held the original already, so Kast wrote nothing. */
    @Serializable
    @SerialName("ALREADY_ORIGINAL")
    data class AlreadyOriginal(val edit: ChangeRestoreEdit) : ChangeRestoreResult

    /** An earlier restore ended the edit. Kast did not read the file, which can hold later changes. */
    @Serializable
    @SerialName("ALREADY_RESTORED")
    data class AlreadyRestored(val edit: ChangeRestoreEdit) : ChangeRestoreResult

    /** The file holds the original again. [found] is what it held before. */
    @Serializable
    @SerialName("RESTORED")
    data class Restored(val edit: ChangeRestoreEdit, val found: ChangeRestoreReplacedDocument) : ChangeRestoreResult

    /** The user kept the content of the file. */
    @Serializable @SerialName("KEPT") data class Kept(val edit: ChangeRestoreEdit) : ChangeRestoreResult
}

@Serializable
data class ChangeRestoreEdit(
    @SerialName("plan_identity") val planIdentity: ProtocolText,
    @Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText,
)

@Serializable
enum class ChangeRestoreReplacedDocument {
    /** The new text of the edit. */
    EDITED,
    /** Nothing, or only the first part of the original or of the new text. */
    PARTIAL,
    /** Other content, which the user agreed to lose. */
    OTHER,
}

/** The shape of the operation needs this type. No run gives it, because an edit has an end or it has none. */
@Serializable
enum class ChangeRestoreQualification : OperationQualification {
    END_UNCONFIRMED
}

/** The edit stays as it was. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface ChangeRestoreRejection : OperationRejection {
    @Serializable
    @SerialName("EDIT_NOT_FOUND")
    data class EditNotFound(@SerialName("plan_identity") val planIdentity: ProtocolText) : ChangeRestoreRejection

    /** The edit has a plan, and no command applied it. */
    @Serializable
    @SerialName("EDIT_NOT_STARTED")
    data class EditNotStarted(val edit: ChangeRestoreEdit) : ChangeRestoreRejection

    /** The edit has the end [end] already, and the decision asks for another one. */
    @Serializable
    @SerialName("EDIT_ENDED")
    data class EditEnded(val edit: ChangeRestoreEdit, val end: ChangeRestoreEndDocument) : ChangeRestoreRejection

    /**
     * The edit completed, and another one did not. The undo of a completed edit could hide what the other one needs.
     */
    @Serializable
    @SerialName("OTHER_EDIT_UNFINISHED")
    data class OtherEditUnfinished(val workspace: ProtocolText, val edit: ChangeRestoreEdit) : ChangeRestoreRejection

    /** [edits] holds at most [MAX_LISTED_EDITS] of the [total] edits. */
    @Serializable
    @SerialName("SEVERAL_UNFINISHED")
    data class SeveralUnfinished(
        val workspace: ProtocolText,
        @ProtocolCollectionConstraint(minimumItems = 1, maximumItems = MAX_LISTED_EDITS)
        val edits: BoundedProtocolList<ChangeRestoreEdit>,
        @ProtocolIntegerConstraint(minimum = 2) val total: Int,
    ) : ChangeRestoreRejection

    /** The decision names [named], and the edit changed another file. */
    @Serializable
    @SerialName("FILE_NOT_IN_EDIT")
    data class FileNotInEdit(
        val edit: ChangeRestoreEdit,
        @Serializable(with = WorkspaceFileTextSerializer::class) val named: ProtocolText,
    ) : ChangeRestoreRejection

    /** Kast does not know the content of the file, so only the user can decide. */
    @Serializable
    @SerialName("DECISION_REQUIRED")
    data class DecisionRequired(
        val workspace: ProtocolText,
        val edit: ChangeRestoreEdit,
        val found: ChangeRestoreUnknownDocument,
        val original: ChangeRestoreOriginalDocument,
    ) : ChangeRestoreRejection

    @Serializable
    @SerialName("FILE_UNAVAILABLE")
    data class FileUnavailable(val edit: ChangeRestoreEdit, val reason: ChangeRestoreFileFailure) :
        ChangeRestoreRejection

    /** The write or its check failed. The file can hold the original, its earlier content or a part. */
    @Serializable
    @SerialName("WRITE_UNCONFIRMED")
    data class WriteUnconfirmed(val edit: ChangeRestoreEdit) : ChangeRestoreRejection

    @Serializable
    @SerialName("RECORD_UNAVAILABLE")
    data class RecordUnavailable(val reason: ChangeRestoreRecordFailure) : ChangeRestoreRejection

    /** The IDE did not give a stable view of the workspace. */
    @Serializable @SerialName("WORKSPACE_UNAVAILABLE") data object WorkspaceUnavailable : ChangeRestoreRejection
}

const val MAX_LISTED_EDITS: Int = 20

/** What an ended edit left in its file at its end. The file can hold later changes. */
@Serializable
enum class ChangeRestoreEndDocument {
    ORIGINAL,
    KEPT,
}

@Serializable
enum class ChangeRestoreUnknownDocument {
    OTHER,
    MISSING,
}

/** The original of the file, for a comparison. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface ChangeRestoreOriginalDocument {
    @Serializable @SerialName("TEXT") data class Text(val text: String) : ChangeRestoreOriginalDocument

    /** The answer has no space for the text. Kast keeps it, and `--overwrite` can still write it. */
    @Serializable
    @SerialName("TOO_LARGE")
    data class TooLarge(@ProtocolIntegerConstraint(minimum = 0) val bytes: Int) : ChangeRestoreOriginalDocument
}

@Serializable
enum class ChangeRestoreFileFailure {
    /** The file is not there, so nothing can be overwritten. */
    MISSING,
    UNREADABLE,
    TOO_LARGE,
    READ_ONLY,
    /** The IDE holds text for the file that is not on disk. */
    UNSAVED,
}

@Serializable
enum class ChangeRestoreRecordFailure {
    /** Another process restores the same edit now. */
    RESTORE_IN_PROGRESS,
    /** The record of the edit changed during the run. */
    RECORD_CHANGED,
    STORAGE_UNAVAILABLE,
    /** The stored original does not agree with its own checks, so Kast does not write it. */
    CORRUPT_RECORD,
}

interface ChangeRestoreCapability : CapabilityMarker

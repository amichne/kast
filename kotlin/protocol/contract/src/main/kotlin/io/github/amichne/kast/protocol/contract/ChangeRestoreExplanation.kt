package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.Serializable

/** The public command that ends an interrupted edit. Each text that tells the user about such an edit names it. */
const val EDIT_RESTORE_COMMAND: String = "kast edit restore"

/** Restores the one unfinished edit of [workspace], from any directory. */
fun editRestoreCommand(workspace: String): String = "$EDIT_RESTORE_COMMAND --workspace ${shellWord(workspace)}"

@Serializable
enum class ChangeRestoreStep {
    RESTORE,
    KEEP,
    OVERWRITE,
}

/** A command that the user can run next. It works from any directory. */
@Serializable data class ChangeRestoreCommandDocument(val step: ChangeRestoreStep, val command: String)

fun ChangeRestoreResult.explanation(): String =
    when (this) {
        ChangeRestoreResult.NothingUnfinished -> "The workspace has no unfinished edit."
        is ChangeRestoreResult.NotWritten -> "The edit stopped before it wrote to ${edit.file.value}."
        is ChangeRestoreResult.AlreadyOriginal ->
            "${edit.file.value} holds its content from before the edit. Kast wrote nothing."
        is ChangeRestoreResult.AlreadyRestored ->
            "An earlier restore ended this edit. Kast did not read ${edit.file.value} again."
        is ChangeRestoreResult.Restored -> "${edit.file.value} holds its content from before the edit again."
        is ChangeRestoreResult.Kept -> "${edit.file.value} keeps its content, and the edit is closed."
    }

fun ChangeRestoreRejection.explanation(): String =
    when (this) {
        is ChangeRestoreRejection.EditNotFound -> "This workspace has no edit with the identity ${planIdentity.value}."
        is ChangeRestoreRejection.EditNotStarted ->
            "The edit has a plan, but no command applied it. There is nothing to restore."
        is ChangeRestoreRejection.EditEnded -> end.sentence(edit.file.value)
        is ChangeRestoreRejection.OtherEditUnfinished ->
            "Another edit in this workspace did not finish. End it first, then undo the edit of ${edit.file.value}."
        is ChangeRestoreRejection.SeveralUnfinished ->
            "The workspace has $total unfinished edits. Name one of them with --edit."
        is ChangeRestoreRejection.FileNotInEdit -> "The edit changed ${edit.file.value}, not ${named.value}."
        is ChangeRestoreRejection.DecisionRequired -> "${edit.file.value} ${found.sentence()} Kast wrote nothing."
        is ChangeRestoreRejection.FileUnavailable -> "${reason.sentence(edit.file.value)} Kast wrote nothing."
        is ChangeRestoreRejection.WriteUnconfirmed ->
            "Kast could not confirm that ${edit.file.value} holds the original. Run the command again."
        is ChangeRestoreRejection.RecordUnavailable -> reason.sentence()
        ChangeRestoreRejection.WorkspaceUnavailable ->
            "The IDE did not give a stable view of the workspace, or the workspace changed during the run. " +
                "Run the command again."
    }

fun ChangeRestoreRejection.commands(): List<ChangeRestoreCommandDocument> =
    when (this) {
        is ChangeRestoreRejection.OtherEditUnfinished ->
            listOf(ChangeRestoreCommandDocument(ChangeRestoreStep.RESTORE, editRestoreCommand(workspace.value)))
        is ChangeRestoreRejection.SeveralUnfinished ->
            edits.values.map { ChangeRestoreCommandDocument(ChangeRestoreStep.RESTORE, it.command(workspace)) }
        is ChangeRestoreRejection.DecisionRequired -> {
            val keep =
                ChangeRestoreCommandDocument(
                    ChangeRestoreStep.KEEP,
                    "${edit.command(workspace)} --keep ${shellWord(edit.file.value)}",
                )
            when (found) {
                ChangeRestoreUnknownDocument.OTHER ->
                    listOf(
                        keep,
                        ChangeRestoreCommandDocument(
                            ChangeRestoreStep.OVERWRITE,
                            "${edit.command(workspace)} --overwrite ${shellWord(edit.file.value)}",
                        ),
                    )
                ChangeRestoreUnknownDocument.MISSING -> listOf(keep)
            }
        }
        is ChangeRestoreRejection.EditNotFound,
        is ChangeRestoreRejection.EditNotStarted,
        is ChangeRestoreRejection.EditEnded,
        is ChangeRestoreRejection.FileNotInEdit,
        is ChangeRestoreRejection.FileUnavailable,
        is ChangeRestoreRejection.WriteUnconfirmed,
        is ChangeRestoreRejection.RecordUnavailable,
        ChangeRestoreRejection.WorkspaceUnavailable -> emptyList()
    }

private fun ChangeRestoreEdit.command(workspace: ProtocolText): String =
    "${editRestoreCommand(workspace.value)} --edit ${shellWord(planIdentity.value)}"

private fun ChangeRestoreEndDocument.sentence(file: String): String =
    when (this) {
        ChangeRestoreEndDocument.ORIGINAL ->
            "This edit ended already with the original in $file, so --keep has nothing to decide. Kast wrote nothing."
        ChangeRestoreEndDocument.KEPT ->
            "This edit ended already, because --keep kept the content of $file. Kast wrote nothing. " +
                "To get the original, use your version control system."
    }

private fun ChangeRestoreUnknownDocument.sentence(): String =
    when (this) {
        ChangeRestoreUnknownDocument.OTHER ->
            "changed after the edit. Use --keep to keep its content, or --overwrite to lose it and get the original."
        ChangeRestoreUnknownDocument.MISSING ->
            "is not there. Use --keep to accept that. To get the original, make an empty file there and " +
                "run the command again."
    }

private fun ChangeRestoreFileFailure.sentence(file: String): String =
    when (this) {
        ChangeRestoreFileFailure.MISSING ->
            "$file is not there. To get the original, make an empty file there and run the command again."
        ChangeRestoreFileFailure.UNREADABLE -> "Kast cannot read $file."
        ChangeRestoreFileFailure.TOO_LARGE -> "$file is larger than the limit for one source file."
        ChangeRestoreFileFailure.READ_ONLY -> "$file is read-only. Make it writable, then run the command again."
        ChangeRestoreFileFailure.UNSAVED ->
            "The IDE has text for $file that is not on disk. Save the file first, or reload it from disk."
    }

private fun ChangeRestoreRecordFailure.sentence(): String =
    when (this) {
        ChangeRestoreRecordFailure.RESTORE_IN_PROGRESS -> "Another process restores this edit now."
        ChangeRestoreRecordFailure.RECORD_CHANGED ->
            "The record of the edit changed during the run. Run the command again."
        ChangeRestoreRecordFailure.STORAGE_UNAVAILABLE -> "Kast cannot read or write the records of its edits."
        ChangeRestoreRecordFailure.CORRUPT_RECORD ->
            "The stored original does not agree with its own checks, so Kast did not write it. " +
                "Get the original from your version control system."
    }

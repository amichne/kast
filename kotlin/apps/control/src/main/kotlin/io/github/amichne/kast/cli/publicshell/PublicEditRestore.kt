package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.CommandOperation
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.direct.editIdentity
import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeRestoreDecisionDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreRequest
import io.github.amichne.kast.protocol.contract.ChangeRestoreTargetDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import java.io.IOException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.serialization.Serializable

/** What the caller decided about a file with other content. Each path is as typed. */
internal sealed interface PublicRestoreDecision {
    data object Ask : PublicRestoreDecision

    data class Keep(val file: String) : PublicRestoreDecision

    data class Overwrite(val file: String) : PublicRestoreDecision
}

/** The flags of `kast edit restore`, for its input schema. */
@Serializable
internal data class EditRestoreInput(
    val edit: String? = null,
    val keep: String? = null,
    val overwrite: String? = null,
)

internal fun editRestoreArguments(
    workspace: PublicCliWorkspace,
    arguments: LexicalArguments,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val edit =
        when (val target = restoreTarget(arguments)) {
            is Refinement.Refined -> target.value
            is Refinement.Rejected -> return target
        }
    return when (val decision = restoreDecision(arguments)) {
        is Refinement.Refined -> Refinement.Refined(PublicCliCommand.RestoreEdit(workspace, edit, decision.value))
        is Refinement.Rejected -> decision
    }
}

private fun restoreTarget(
    arguments: LexicalArguments
): Refinement<ChangeRestoreTargetDocument, PublicCliArgumentFailure> {
    val identity = arguments[PublicCliFlag.EDIT] ?: return Refinement.Refined(ChangeRestoreTargetDocument.Unfinished)
    if (!editIdentity.matches(identity)) return PublicCliFlag.EDIT.invalidValue()
    return when (val text = ProtocolText.parse(identity)) {
        is Refinement.Refined -> Refinement.Refined(ChangeRestoreTargetDocument.Edit(text.value))
        is Refinement.Rejected -> PublicCliFlag.EDIT.invalidValue()
    }
}

private fun restoreDecision(arguments: LexicalArguments): Refinement<PublicRestoreDecision, PublicCliArgumentFailure> {
    val keep = arguments[PublicCliFlag.KEEP]
    val overwrite = arguments[PublicCliFlag.OVERWRITE]
    return when {
        keep != null && overwrite != null ->
            PublicCliFlag.OVERWRITE.conflicts(PublicCliCombination.ONE_RESTORE_DECISION)
        keep != null ->
            if (keep.isEmpty()) PublicCliFlag.KEEP.invalidValue()
            else Refinement.Refined(PublicRestoreDecision.Keep(keep))
        overwrite != null ->
            if (overwrite.isEmpty()) PublicCliFlag.OVERWRITE.invalidValue()
            else Refinement.Refined(PublicRestoreDecision.Overwrite(overwrite))
        else -> Refinement.Refined(PublicRestoreDecision.Ask)
    }
}

/** Sends one restore to the Host, which decides from the bytes of the file whether it writes. */
internal fun prepareEditRestore(
    command: PublicCliCommand.RestoreEdit,
    directory: Path,
    session: (Path) -> KastDirectToolSession?,
): PublicPreparedOutput {
    val changed =
        when (val decision = command.changed.inDirectory(directory)) {
            is Refinement.Refined -> decision.value
            is Refinement.Rejected -> return publicFailure(decision.failure)
        }
    return prepareCommandOperation(
        operation = CommandOperation.Restore(ChangeRestoreRequest(command.edit, changed)),
        workspace = command.workspace,
        directory = directory,
        session = session,
    )
}

private fun PublicRestoreDecision.inDirectory(
    directory: Path
): Refinement<ChangeRestoreDecisionDocument, ToolRpcFailure> =
    when (this) {
        PublicRestoreDecision.Ask -> Refinement.Refined(ChangeRestoreDecisionDocument.Ask)
        is PublicRestoreDecision.Keep ->
            when (val named = absoluteFile(directory, file)) {
                is Refinement.Refined -> Refinement.Refined(ChangeRestoreDecisionDocument.Keep(named.value))
                is Refinement.Rejected -> named
            }
        is PublicRestoreDecision.Overwrite ->
            when (val named = absoluteFile(directory, file)) {
                is Refinement.Refined -> Refinement.Refined(ChangeRestoreDecisionDocument.Overwrite(named.value))
                is Refinement.Rejected -> named
            }
    }

private fun absoluteFile(directory: Path, file: String): Refinement<ProtocolText, ToolRpcFailure> {
    val absolute =
        try {
            directory.resolve(file).toAbsolutePath().normalize()
        } catch (_: InvalidPathException) {
            return Refinement.Rejected(ToolRpcFailure.INVALID_ARGUMENTS)
        }
    return when (val text = ProtocolText.parse(throughRealDirectory(absolute).toString())) {
        is Refinement.Refined -> text
        is Refinement.Rejected -> Refinement.Rejected(ToolRpcFailure.INVALID_ARGUMENTS)
    }
}

/**
 * An edit records its file below the real workspace root, and the caller can stand in a linked directory. The file can
 * be absent, so only its directory is resolved. When that fails, the Host compares the path as typed and names the file
 * of the edit.
 */
private fun throughRealDirectory(file: Path): Path {
    val parent = file.parent ?: return file
    return try {
        parent.toRealPath().resolve(file.fileName)
    } catch (_: IOException) {
        file
    }
}

package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.MAXIMUM_PROTOCOL_TEXT_LENGTH
import io.github.amichne.kast.cli.direct.CommandOperation
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.decodeToolRpcInput
import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeCleanupRequest
import io.github.amichne.kast.protocol.contract.InspectionRunRequest
import io.github.amichne.kast.protocol.contract.InspectionSelectionDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.serialization.Serializable

/** What a command does with the inspections that it runs. */
internal enum class PublicInspectionAction {
    REPORT,
    CLEAN_UP,
}

/** The flags of `kast inspection run` and `kast edit cleanup`, for their input schema. */
@Serializable internal data class InspectionInput(val path: String, val profile: String)

/** The file of `--profile` is not text that Kast can send to the IDE. */
internal data class InspectionProfileUnread(val reason: PublicInputReadFailure) : PublicCliInputFailure

internal fun inspectionArguments(
    workspace: PublicCliWorkspace,
    arguments: LexicalArguments,
    action: PublicInspectionAction,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val path =
        when (val named = arguments[PublicCliFlag.PATH]) {
            null -> return PublicCliFlag.PATH.missingValue()
            else ->
                when (val text = ProtocolText.parse(named)) {
                    is Refinement.Refined -> text.value
                    is Refinement.Rejected -> return PublicCliFlag.PATH.invalidValue()
                }
        }
    return when (val profile = arguments[PublicCliFlag.PROFILE]) {
        null -> PublicCliFlag.PROFILE.missingValue()
        "" -> PublicCliFlag.PROFILE.invalidValue()
        else -> Refinement.Refined(PublicCliCommand.Inspect(workspace, path, profile, action))
    }
}

/** Reads the profile first, so an unreadable profile starts no session. */
internal fun prepareInspection(
    command: PublicCliCommand.Inspect,
    directory: Path,
    session: (Path) -> KastDirectToolSession?,
    diagnostic: (String) -> Unit,
): PublicPreparedOutput {
    val profile =
        when (val read = readProfile(directory, command.profile)) {
            is Refinement.Refined -> read.value
            is Refinement.Rejected -> return rejectInput(InspectionProfileUnread(read.failure), diagnostic)
        }
    val selection = InspectionSelectionDocument(path = command.path, profile = profile)
    return prepareCommandOperation(
        operation =
            when (command.action) {
                PublicInspectionAction.REPORT ->
                    CommandOperation.Read(DaemonCanonicalRead.InspectionRun(InspectionRunRequest(selection)))
                PublicInspectionAction.CLEAN_UP -> CommandOperation.Cleanup(ChangeCleanupRequest(selection))
            },
        workspace = command.workspace,
        directory = directory,
        session = session,
    )
}

private fun readProfile(directory: Path, file: String): Refinement<ProtocolText, PublicInputReadFailure> {
    val bytes =
        try {
            Files.newInputStream(directory.resolve(file)).use { it.readNBytes(MAXIMUM_PROTOCOL_TEXT_LENGTH + 1) }
        } catch (_: IOException) {
            return Refinement.Rejected(PublicInputReadFailure.IO)
        } catch (_: InvalidPathException) {
            return Refinement.Rejected(PublicInputReadFailure.INVALID)
        }
    if (bytes.size > MAXIMUM_PROTOCOL_TEXT_LENGTH) return Refinement.Rejected(PublicInputReadFailure.TOO_LARGE)
    return when (val text = decodeToolRpcInput(bytes)) {
        is Refinement.Rejected -> Refinement.Rejected(PublicInputReadFailure.INVALID)
        is Refinement.Refined ->
            when (val admitted = ProtocolText.parse(text.value.removePrefix("\uFEFF"))) {
                is Refinement.Refined -> admitted
                is Refinement.Rejected -> Refinement.Rejected(PublicInputReadFailure.INVALID)
            }
    }
}

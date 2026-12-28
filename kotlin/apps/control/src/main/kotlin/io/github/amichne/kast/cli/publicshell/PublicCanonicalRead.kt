package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.InstalledToolAdmission
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.InvocationRecordKind
import io.github.amichne.kast.cli.rpc.ToolResults
import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.presentToolRpcExit
import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import java.nio.file.InvalidPathException
import java.nio.file.Path

internal fun prepareDeclaredEffectsCheck(
    command: PublicCliCommand.DeclaredEffectsCheck,
    directory: Path,
    session: (Path) -> KastDirectToolSession?,
): PublicPreparedOutput =
    prepareCanonicalRead(
        read = DaemonCanonicalRead.DeclaredEffectsCheck,
        workspace = command.workspace,
        directory = directory,
        session = session,
    )

/** Runs a canonical read that has no public tool: same session, witness, root and admission as a query. */
internal fun prepareCanonicalRead(
    read: DaemonCanonicalRead,
    workspace: PublicCliWorkspace,
    directory: Path,
    session: (Path) -> KastDirectToolSession?,
): PublicPreparedOutput {
    val root =
        try {
            when (workspace) {
                PublicCliWorkspace.Current -> directory
                is PublicCliWorkspace.Selected -> directory.resolve(workspace.path).normalize()
            }
        } catch (_: InvalidPathException) {
            return publicFailure(ToolRpcFailure.INVALID_ARGUMENTS)
        }
    val installed = session(root) ?: return publicFailure(ToolRpcFailure.CATALOG_UNAVAILABLE)
    return installed.beginInvocation(InvocationRecordKind.RPC)?.use { invokeCanonicalRead(read, installed) }
        ?: publicFailure(ToolRpcFailure.OBSERVATION_UNAVAILABLE)
}

/** The one call of an invocation that is already open. */
internal fun invokeCanonicalRead(read: DaemonCanonicalRead, session: KastDirectToolSession): PublicPreparedOutput =
    when {
        session.admission() != InstalledToolAdmission.AVAILABLE -> publicFailure(ToolRpcFailure.INSTALLATION_STOPPED)
        else ->
            when (val root = session.root()) {
                is CanonicalRootDiscovery.Rejected -> preparePublicReply(ToolRpcReply.Rejected.outOfScope(root.failure))
                is CanonicalRootDiscovery.Discovered -> {
                    val exit = session.invokeCanonical(read)
                    preparePublicReply(
                            presentToolRpcExit(exit) { ToolResults.validatesOperation(read.operation(), it) }
                        )
                        .withRuntimeExit(exit)
                }
            }
    }

private fun DaemonCanonicalRead.operation(): CanonicalOperation =
    when (this) {
        is DaemonCanonicalRead.SourceRead -> CanonicalOperation.SOURCE_READ
        DaemonCanonicalRead.DeclaredEffectsCheck -> CanonicalOperation.DECLARED_EFFECTS_CHECK
        is DaemonCanonicalRead.CallReplacementPlan -> CanonicalOperation.CALL_REPLACEMENT_PLAN
    }

package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.DaemonCanonicalRead
import io.github.amichne.kast.cli.direct.InstalledToolAdmission
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.mcp.McpStructuredResults
import io.github.amichne.kast.cli.rpc.InvocationRecordKind
import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.cli.rpc.presentToolRpcExit
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** The check is a canonical read with no public tool: same session, witness, root and admission as a query. */
internal fun preparePacksCheck(
    command: PublicCliCommand.PacksCheck,
    directory: Path,
    session: (Path, PublicToolCatalog) -> KastDirectToolSession?,
): PublicPreparedOutput {
    val root =
        try {
            when (val selection = command.workspace) {
                PublicCliWorkspace.Current -> directory
                is PublicCliWorkspace.Selected -> directory.resolve(selection.path).normalize()
            }
        } catch (_: InvalidPathException) {
            return publicFailure(ToolRpcFailure.INVALID_ARGUMENTS)
        }
    val installed =
        session(root, PublicToolCatalog.COMPLETE) ?: return publicFailure(ToolRpcFailure.CATALOG_UNAVAILABLE)
    return installed.beginInvocation(InvocationRecordKind.RPC)?.use { invokePacksCheck(installed) }
        ?: publicFailure(ToolRpcFailure.OBSERVATION_UNAVAILABLE)
}

internal fun invokePacksCheck(session: KastDirectToolSession): PublicPreparedOutput =
    when {
        session.admission() != InstalledToolAdmission.AVAILABLE -> publicFailure(ToolRpcFailure.INSTALLATION_STOPPED)
        else ->
            when (session.root()) {
                is CanonicalRootDiscovery.Rejected -> publicFailure(ToolRpcFailure.OUT_OF_SCOPE)
                is CanonicalRootDiscovery.Discovered -> {
                    val exit = session.invokeCanonical(DaemonCanonicalRead.PacksCheck)
                    preparePublicReply(
                            presentToolRpcExit(exit) {
                                McpStructuredResults.validatesOperation(CanonicalOperation.PACKS_CHECK, it)
                            }
                        )
                        .withRuntimeExit(exit)
                }
            }
    }

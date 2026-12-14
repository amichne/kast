package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.cli.direct.InstalledToolAdmission
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.InvocationRecordKind
import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.presentToolRpcExit
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.serialization.json.jsonObject

/** `kast query sites --ref REF [relation scope] [--accounted] [--list-callable-references]`. */
internal fun sitesCommand(
    arguments: LexicalArguments,
    catalog: PublicToolCatalog,
    workspace: PublicCliWorkspace,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val reference = arguments[PublicCliFlag.REF] ?: return Refinement.Rejected(PublicCliArgumentFailure.MISSING_VALUE)
    val request =
        SitesRequest(
            reference = reference,
            domain = relationDomain(arguments),
            callableReferences =
                if (arguments.has(PublicCliFlag.LIST_CALLABLE_REFERENCES)) SitesCallableReferences.LISTED
                else SitesCallableReferences.COUNTED,
            accounting =
                if (arguments.has(PublicCliFlag.ACCOUNTED)) SitesAccounting.REPORTED else SitesAccounting.OMITTED,
        )
    return Refinement.Refined(PublicCliCommand.Sites(catalog, workspace, request))
}

/** Every query of one sites command runs in one invocation, with the session, witness and admission of a query. */
internal fun prepareSites(
    command: PublicCliCommand.Sites,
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
    val installed = session(root, command.catalog) ?: return publicFailure(ToolRpcFailure.CATALOG_UNAVAILABLE)
    return installed.beginInvocation(InvocationRecordKind.RPC)?.use { invokeSites(installed, command.request) }
        ?: publicFailure(ToolRpcFailure.OBSERVATION_UNAVAILABLE)
}

internal fun invokeSites(session: KastDirectToolSession, request: SitesRequest): PublicPreparedOutput =
    when {
        session.admission() != InstalledToolAdmission.AVAILABLE -> publicFailure(ToolRpcFailure.INSTALLATION_STOPPED)
        !session.supports(PublicToolIdentity.QUERY_SYMBOLS.toolName) -> publicFailure(ToolRpcFailure.UNKNOWN_TOOL)
        else ->
            when (val root = session.root()) {
                is CanonicalRootDiscovery.Rejected -> publicFailure(ToolRpcFailure.OUT_OF_SCOPE)
                is CanonicalRootDiscovery.Discovered ->
                    presentSites(
                        SitesCollector(sessionSitesTool(session), workspaceFiles(root.root.path)).collect(request)
                    )
            }
    }

internal fun presentSites(outcome: SitesOutcome): PublicPreparedOutput =
    when (outcome) {
        is SitesOutcome.Reported ->
            PublicPreparedOutput(
                sitesReportJson.encodeToString(SitesReport.serializer(), outcome.report),
                PublicShellExit.COMPLETE,
            )
        is SitesStop.Refused ->
            PublicPreparedOutput(
                sitesReportJson.encodeToString(SitesRefusal.serializer(), SitesRefusal(reason = outcome.reason)),
                outcome.reason.exit,
            )
        is SitesStop.Passed -> outcome.output
    }

/** Each action is admitted as the lowered flags of the same command would be, then runs in the open invocation. */
internal fun sessionSitesTool(session: KastDirectToolSession): SitesTool = SitesTool { action ->
    val arguments = flagJson.encodeToJsonElement(CliEnvelope.serializer(), CliEnvelope(action)).jsonObject
    when (val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, arguments, session.queryCatalog)) {
        is Refinement.Rejected -> {
            val reply = ToolRpcReply.Rejected.publicInput(admitted.failure)
            SitesExchange(reply, preparePublicReply(reply))
        }
        is Refinement.Refined -> {
            val exit = session.invokeAdmitted(admitted.value)
            val reply = presentToolRpcExit(admitted.value.identity.toolName, exit)
            SitesExchange(reply, preparePublicReply(reply, elapsedGrant(admitted.value)).withRuntimeExit(exit))
        }
    }
}

/** A page names each file relative to the workspace root. */
internal fun workspaceFiles(root: Path): SitesFiles = SitesFiles { file ->
    try {
        val path = root.resolve(file)
        if (Files.isRegularFile(path)) Files.readAllBytes(path) else null
    } catch (_: InvalidPathException) {
        null
    } catch (_: IOException) {
        null
    }
}

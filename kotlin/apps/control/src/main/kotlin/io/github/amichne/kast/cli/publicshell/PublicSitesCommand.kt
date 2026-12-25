package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.InstalledToolAdmission
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.cli.rpc.InvocationRecordKind
import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.presentToolRpcExit
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.io.IOException
import java.nio.file.Files
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.serialization.json.jsonObject

/**
 * `report sites --ref REF [relation scope] [--accepted-completeness=partial] [--accounted] [--list-callable-references]
 * [--omit-line-text]`.
 */
internal fun sitesCommand(
    arguments: LexicalArguments,
    workspace: PublicCliWorkspace,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val reference = arguments[PublicCliFlag.REF] ?: return PublicCliFlag.REF.missingValue()
    val accepted =
        when (val parsed = parseAcceptedCompleteness(arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    val domain =
        when (val parsed = relationDomain(arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    val request =
        SitesRequest(
            reference = reference,
            domain = domain,
            callableReferences =
                if (arguments.has(PublicCliFlag.LIST_CALLABLE_REFERENCES)) SitesCallableReferences.LISTED
                else SitesCallableReferences.COUNTED,
            accounting =
                if (arguments.has(PublicCliFlag.ACCOUNTED)) SitesAccounting.REPORTED else SitesAccounting.OMITTED,
            lineText = if (arguments.has(PublicCliFlag.OMIT_LINE_TEXT)) SitesLineText.OMITTED else SitesLineText.LISTED,
            acceptedCompleteness = accepted,
        )
    return Refinement.Refined(PublicCliCommand.Sites(workspace, request))
}

/** Every query of one sites command runs in one invocation, with the session, witness and admission of a query. */
internal fun prepareSites(
    command: PublicCliCommand.Sites,
    directory: Path,
    session: (Path) -> KastDirectToolSession?,
): PublicPreparedOutput =
    prepareComposite(command.workspace, directory, session) { installed, root ->
        presentSites(SitesCollector(sessionSitesTool(installed), workspaceFiles(root)).collect(command.request))
    }

/**
 * A composite command: many admitted queries in one invocation of one installed session, with the session, witness and
 * admission of a single query. [run] receives the session and its canonical workspace root.
 */
internal fun prepareComposite(
    workspace: PublicCliWorkspace,
    directory: Path,
    session: (Path) -> KastDirectToolSession?,
    run: (KastDirectToolSession, Path) -> PublicPreparedOutput,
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
    return installed.beginInvocation(InvocationRecordKind.RPC)?.use { invokeComposite(installed, run) }
        ?: publicFailure(ToolRpcFailure.OBSERVATION_UNAVAILABLE)
}

internal fun invokeComposite(
    session: KastDirectToolSession,
    run: (KastDirectToolSession, Path) -> PublicPreparedOutput,
): PublicPreparedOutput =
    when {
        session.admission() != InstalledToolAdmission.AVAILABLE -> publicFailure(ToolRpcFailure.INSTALLATION_STOPPED)
        !session.supports(PublicToolIdentity.QUERY_SYMBOLS) -> publicFailure(ToolRpcFailure.UNKNOWN_TOOL)
        else ->
            when (val root = session.root()) {
                is CanonicalRootDiscovery.Rejected -> preparePublicReply(ToolRpcReply.Rejected.outOfScope(root.failure))
                is CanonicalRootDiscovery.Discovered -> run(session, root.root.path)
            }
    }

internal fun presentSites(outcome: SitesOutcome): PublicPreparedOutput =
    when (outcome) {
        // A partial report keeps its confirmed sites, and its status says that it is not complete, as callers does.
        is SitesOutcome.Reported ->
            PublicPreparedOutput(
                sitesReportJson.encodeToString(SitesReport.serializer(), outcome.report),
                when (outcome.report.completeness.state) {
                    CompletenessState.COMPLETE -> PublicShellExit.COMPLETE
                    CompletenessState.PARTIAL -> PublicShellExit.SEMANTIC
                },
                answer =
                    when (outcome.report.completeness.state) {
                        CompletenessState.COMPLETE -> PublicSemanticAnswer.ABSENT
                        // A filter reads a partial report too. Its exit status keeps the gap.
                        CompletenessState.PARTIAL -> PublicSemanticAnswer.PARTIAL
                    },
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
    when (val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, arguments)) {
        is Refinement.Rejected -> {
            val reply = ToolRpcReply.Rejected.publicInput(admitted.failure)
            SitesExchange(reply, preparePublicReply(reply))
        }
        is Refinement.Refined -> {
            val exit = session.invokeAdmitted(admitted.value)
            val reply = presentToolRpcExit(admitted.value.identity, exit)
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

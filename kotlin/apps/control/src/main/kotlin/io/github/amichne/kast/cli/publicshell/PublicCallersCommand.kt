package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import java.nio.file.Path

/** `kast query callers --ref REF [relation scope] [--declared-effects[=IDS]] [--accepted-completeness=partial]`. */
internal fun callersCommand(
    arguments: LexicalArguments,
    catalog: PublicToolCatalog,
    workspace: PublicCliWorkspace,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val reference = arguments[PublicCliFlag.REF] ?: return Refinement.Rejected(PublicCliArgumentFailure.MISSING_VALUE)
    val sets =
        when (val parsed = parseDeclaredEffects(arguments)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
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
        CallersRequest(
            reference = reference,
            domain = domain,
            declaredEffects = sets,
            acceptedCompleteness = accepted,
        )
    return Refinement.Refined(PublicCliCommand.Callers(catalog, workspace, request))
}

/** Every query of one callers command runs in one invocation, with the session, witness and admission of a query. */
internal fun prepareCallers(
    command: PublicCliCommand.Callers,
    directory: Path,
    session: (Path, PublicToolCatalog) -> KastDirectToolSession?,
): PublicPreparedOutput =
    prepareComposite(command.catalog, command.workspace, directory, session) { installed, root ->
        presentCallers(CallersCollector(sessionSitesTool(installed), workspaceFiles(root)).collect(command.request))
    }

/** A complete report exits 0; an incomplete one exits 10, as every other public query does for an unproven answer. */
internal fun presentCallers(outcome: CallersOutcome): PublicPreparedOutput =
    when (outcome) {
        is CallersOutcome.Reported ->
            PublicPreparedOutput(
                encodeCallersReport(outcome.report),
                when (outcome.report) {
                    is CallersReport.Complete -> PublicShellExit.COMPLETE
                    is CallersReport.Incomplete -> PublicShellExit.SEMANTIC
                },
            )
        is CallersOutcome.Refused ->
            PublicPreparedOutput(
                sitesReportJson.encodeToString(CallersRefusal.serializer(), CallersRefusal(reason = outcome.reason)),
                outcome.reason.exit,
            )
        is CallersOutcome.Stopped -> presentSites(outcome.stop)
    }

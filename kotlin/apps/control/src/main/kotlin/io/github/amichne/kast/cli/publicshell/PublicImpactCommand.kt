package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryImpactFlowDocument
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import java.nio.file.Path

/**
 * `kast query impact --ref REF [--seed N] [--flow FLOW] [relation scope] [--declared-effects[=IDS]]
 * [--accepted-completeness=partial]`.
 */
internal fun impactCommand(
    arguments: LexicalArguments,
    catalog: PublicToolCatalog,
    workspace: PublicCliWorkspace,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    val reference = arguments[PublicCliFlag.REF] ?: return Refinement.Rejected(PublicCliArgumentFailure.MISSING_VALUE)
    val seed =
        when (val parsed = arguments[PublicCliFlag.SEED]?.let(ImpactSeedIndex::parse)) {
            null -> ImpactSeedIndex.FIRST
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    val flow =
        when (val parsed = arguments[PublicCliFlag.FLOW]?.let(::parseImpactFlow)) {
            null -> QueryImpactFlowDocument.KOTLIN_FORWARD_V1
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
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
    return Refinement.Refined(
        PublicCliCommand.Impact(
            catalog,
            workspace,
            ImpactRequest(reference, seed, flow, domain, sets, accepted),
        )
    )
}

/** Every query of one impact command runs in one invocation, with the session, witness and admission of a query. */
internal fun prepareImpact(
    command: PublicCliCommand.Impact,
    directory: Path,
    session: (Path, PublicToolCatalog) -> KastDirectToolSession?,
): PublicPreparedOutput =
    prepareComposite(command.catalog, command.workspace, directory, session) { installed, _ ->
        presentImpact(ImpactCollector(sessionSitesTool(installed)).collect(command.request))
    }

internal fun presentImpact(outcome: ImpactOutcome): PublicPreparedOutput =
    when (outcome) {
        is ImpactOutcome.Traced ->
            PublicPreparedOutput(
                sitesReportJson.encodeToString(ImpactTracedReport.serializer(), outcome.report),
                PublicShellExit.COMPLETE,
            )
        // The status of the run stays the status of the command: a summary does not make the run complete.
        is ImpactOutcome.Qualified ->
            PublicPreparedOutput(
                sitesReportJson.encodeToString(ImpactQualifiedReport.serializer(), outcome.report),
                outcome.exit,
            )
        is ImpactOutcome.Unseeded ->
            PublicPreparedOutput(
                sitesReportJson.encodeToString(ImpactSeedRefusal.serializer(), outcome.refusal),
                outcome.refusal.reason.exit,
            )
        is ImpactOutcome.Refused ->
            PublicPreparedOutput(
                sitesReportJson.encodeToString(ImpactRefusal.serializer(), ImpactRefusal(reason = outcome.reason)),
                outcome.reason.exit,
            )
        is ImpactOutcome.Stopped -> presentSites(outcome.stop)
    }

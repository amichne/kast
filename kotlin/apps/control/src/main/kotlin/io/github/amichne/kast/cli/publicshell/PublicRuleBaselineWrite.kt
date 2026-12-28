package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.MAXIMUM_PROTOCOL_TEXT_LENGTH
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * `kast rule baseline FILE`: prints a baseline that accepts each call that the rule finds today, and writes no file.
 */
internal fun prepareRuleBaseline(
    command: PublicCliCommand.RuleBaseline,
    directory: Path,
    session: (Path) -> KastDirectToolSession?,
    diagnostic: (String) -> Unit,
): PublicPreparedOutput =
    when (val rule = readRule(command.file, directory)) {
        is Refinement.Rejected -> rejectInput(rule.failure, diagnostic)
        is Refinement.Refined ->
            prepareComposite(command.workspace, directory, session) { installed, root ->
                val checker = RuleChecker(sessionSitesTool(installed), workspaceFiles(root))
                presentRuleBaseline(checker.baseline(rule.value), diagnostic)
            }
    }

internal sealed interface RuleBaselineOutcome {
    data class Written(val document: RuleBaselineDocument) : RuleBaselineOutcome

    data class Refused(val refusal: RuleBaselineRefusal) : RuleBaselineOutcome
}

/** Why a check of the same source with a baseline could not answer PROVEN_ABSENT. */
@Serializable
internal enum class RuleBaselineRefusalReason {
    /** Kast did not read the whole scope, so a call can be missing. */
    PARTIAL_READ,
    /** Code passes the function as a value. A baseline accepts only direct calls. */
    FUNCTION_VALUES,
    /** An occurrence can be a call. */
    UNCLASSIFIED_OCCURRENCES,
    /** A declaration without a declaration key holds a call. */
    UNNAMED_CALLERS,
    /** The file would be larger than the limit for each input file of Kast, so the check could not read it. */
    FILE_TOO_LARGE,
}

/** A call that no baseline can accept, because no declaration key names the declaration that holds it. */
@Serializable internal data class RuleUnnamedCall(val site: SitesSite, val reason: RuleCallerAbsence)

@Serializable
internal enum class RuleBaselineRefusalType {
    RULE_BASELINE_REFUSED
}

@ConsistentCopyVisibility
@Serializable
internal data class RuleBaselineRefusal
private constructor(
    val type: RuleBaselineRefusalType,
    val reasons: List<RuleBaselineRefusalReason>,
    @SerialName("unnamed_calls") val unnamedCalls: List<RuleUnnamedCall>,
    /** The check of the rule without a baseline. */
    val report: RuleCheckReport,
) {
    companion object {
        fun of(
            open: List<RuleBaselineRefusalReason>,
            unnamed: List<RuleUnnamedCall>,
            report: RuleCheckReport,
        ): RuleBaselineRefusal =
            RuleBaselineRefusal(
                type = RuleBaselineRefusalType.RULE_BASELINE_REFUSED,
                reasons = if (unnamed.isEmpty()) open else open + RuleBaselineRefusalReason.UNNAMED_CALLERS,
                unnamedCalls = unnamed,
                report = report,
            )
    }
}

/** What the evidence leaves open whatever a baseline accepts. */
internal fun RuleEvidence.openReasons(): List<RuleBaselineRefusalReason> = buildList {
    when (completeness.state) {
        CompletenessState.PARTIAL -> add(RuleBaselineRefusalReason.PARTIAL_READ)
        CompletenessState.COMPLETE -> Unit
    }
    if (this@openReasons[RuleOccurrence.FUNCTION_VALUE].isNotEmpty()) add(RuleBaselineRefusalReason.FUNCTION_VALUES)
    if (this@openReasons[RuleOccurrence.UNCLASSIFIED].isNotEmpty())
        add(RuleBaselineRefusalReason.UNCLASSIFIED_OCCURRENCES)
}

/** One entry for each caller, in the order of its key, so that a change of the file is easy to review. */
internal fun ruleBaselineDocument(rule: Rule, calls: List<RuleCall>): RuleBaselineDocument =
    RuleBaselineDocument(
        type = RuleBaselineType.RULE_BASELINE,
        format = RULE_BASELINE_FORMAT,
        rule = rule.id.value,
        target = rule.constraint.targetKey.value,
        entries =
            calls
                .mapNotNull { it.caller.key()?.value }
                .groupingBy { it }
                .eachCount()
                .map { (key, count) -> RuleBaselineEntryDocument(key, count) }
                .sortedWith(compareBy(byCodePoint, RuleBaselineEntryDocument::declarationKey)),
    )

/** The file, as `kast rule baseline` prints it. */
internal fun RuleBaselineDocument.text(): String =
    schemaDisplayJson.encodeToString(RuleBaselineDocument.serializer(), this)

/** The frontend writes the text and one newline, so the file is one byte longer than the text. */
internal fun RuleBaselineDocument.sizeReasons(): List<RuleBaselineRefusalReason> =
    if (text().encodeToByteArray().size + 1 > MAXIMUM_PROTOCOL_TEXT_LENGTH)
        listOf(RuleBaselineRefusalReason.FILE_TOO_LARGE)
    else emptyList()

internal fun presentRuleBaseline(
    outcome: Refinement<RuleBaselineOutcome, SitesStop>,
    diagnostic: (String) -> Unit,
): PublicPreparedOutput =
    when (outcome) {
        is Refinement.Rejected -> presentSites(outcome.failure)
        is Refinement.Refined ->
            when (val result = outcome.value) {
                is RuleBaselineOutcome.Written -> PublicPreparedOutput(result.document.text(), PublicShellExit.COMPLETE)
                is RuleBaselineOutcome.Refused -> {
                    diagnostic(
                        "kast: No baseline: ${result.refusal.reasons.joinToString(", ")}. " +
                            "The output names each place. Do not commit it as a baseline."
                    )
                    PublicPreparedOutput(
                        sitesReportJson.encodeToString(RuleBaselineRefusal.serializer(), result.refusal),
                        PublicShellExit.SEMANTIC,
                        answer = result.refusal.report.refusedAnswer(),
                    )
                }
            }
    }

internal fun RuleCheckReport.refusedAnswer(): PublicSemanticAnswer =
    when (completeness.state) {
        CompletenessState.PARTIAL -> PublicSemanticAnswer.PARTIAL
        CompletenessState.COMPLETE -> PublicSemanticAnswer.FINDING
    }

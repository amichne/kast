package io.github.amichne.kast.cli.publicshell

import kotlinx.serialization.Serializable

/** What a check says about the waivers of its baseline to a command that must leave the waived calls alone. */
internal sealed interface RuleWaivedCalls {
    /** [calls] are all calls that a waiver accepts. [differences] also names the waivers that accept fewer or none. */
    data class Confirmed(val calls: List<RuleWaivedReference>, val differences: List<RuleBaselineDifference>) :
        RuleWaivedCalls

    /** A waiver accepts a call that Kast did not find and that can still be in the source. */
    data class NotConfirmed(val report: RuleCheckReport) : RuleWaivedCalls
}

@Serializable
internal enum class RuleWaiverRefusalType {
    RULE_WAIVERS_NOT_CONFIRMED
}

/** No plan, because it could change a waived call. [report] is the check that did not find each one. */
@Serializable internal data class RuleWaiverRefusal(val type: RuleWaiverRefusalType, val report: RuleCheckReport)

internal fun presentUnconfirmedWaivers(
    report: RuleCheckReport,
    diagnostic: (String) -> Unit,
): PublicPreparedOutput {
    diagnostic(
        "kast: No plan: a waiver accepts more calls than the check found, and the check did not prove that it found " +
            "them all. report.baseline.differences names each such waiver with the state NOT_CONFIRMED."
    )
    return PublicPreparedOutput(
        sitesReportJson.encodeToString(
            RuleWaiverRefusal.serializer(),
            RuleWaiverRefusal(RuleWaiverRefusalType.RULE_WAIVERS_NOT_CONFIRMED, report),
        ),
        PublicShellExit.SEMANTIC,
        answer = report.refusedAnswer(),
    )
}

/** A renamed declaration leaves its waiver behind, and the plan then changes calls that a person meant to keep. */
internal fun RuleWaivedCalls.Confirmed.report(diagnostic: (String) -> Unit) {
    val states = differences.filter { it.waiver != null }.groupingBy { it.state }.eachCount()
    if (states.isNotEmpty())
        diagnostic(
            "kast: The source differs from some waivers: " +
                states.entries.sortedBy { it.key }.joinToString { (state, count) -> "$count $state" } +
                ". Run kast rule check with the same files to see each one."
        )
}

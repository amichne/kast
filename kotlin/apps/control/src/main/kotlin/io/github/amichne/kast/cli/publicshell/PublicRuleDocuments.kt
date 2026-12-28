package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** A row of the references query of a rule. Any other row type is outside its contract and fails the decode. */
@Serializable
internal sealed interface RuleRowDocument {
    @Serializable
    @SerialName("REFERENCE_OCCURRENCE")
    data class Reference(val occurrence: RuleReferenceDocument) : RuleRowDocument
}

@Serializable
internal data class RuleReferenceDocument(
    val occurrence: SitesOccurrenceDocument,
    val context: RelationReferenceContextDocument,
    val usage: RelationReferenceUsageDocument,
    val ownership: RuleOwnershipDocument,
)

/** What a check says about one rule, and the exit status that says the same. */
@Serializable
internal enum class RuleResult(val exit: PublicShellExit) {
    /**
     * The report lists at least one confirmed violation or one stale entry of the baseline. A partial read can have
     * more violations, and it has no stale entry.
     */
    VIOLATED(PublicShellExit.RULE_VIOLATED),
    /** Kast read every source in scope, and no occurrence violates the rule. A baseline names the calls it accepts. */
    PROVEN_ABSENT(PublicShellExit.COMPLETE),
    /** Kast found no violation and cannot say that nothing calls the target. */
    NOT_PROVEN(PublicShellExit.SEMANTIC),
}

/** The occurrences of the target that a rule does not read, counted so that a reader can account for each one. */
internal data class RuleOtherOccurrences(val documentationLinks: Int, val imports: Int, val labels: Int)

/** The occurrences that the report lists with their lines. */
internal data class RuleSites(
    val calls: List<SitesSite>,
    val functionValues: List<SitesSite>,
    val unclassified: List<SitesSite>,
)

/** Whether a check has a baseline, and what it says about it. */
internal sealed interface RuleBaselineUse {
    data object None : RuleBaselineUse

    data class Compared(val report: RuleBaselineReport) : RuleBaselineUse
}

/** The report of one rule. [result] follows from the other fields, so [of] is the only way to state it. */
@OptIn(ExperimentalSerializationApi::class)
@ConsistentCopyVisibility
@Serializable
internal data class RuleCheckReport
private constructor(
    val rule: String,
    val result: RuleResult,
    val completeness: SitesCompleteness,
    val violations: List<SitesSite>,
    /** The places that pass the function as a value, such as `::f`. Each one keeps a complete read from a proof. */
    @SerialName("function_values") val functionValues: List<SitesSite>,
    /** The occurrences that Kast proved neither to be a call nor another form. Each one keeps a read from a proof. */
    val unclassified: List<SitesSite>,
    @SerialName("documentation_links") val documentationLinks: Int,
    @SerialName("import_lines") val importLines: Int,
    val labels: Int,
    /** The constraint of the file, so that a stored report says what it checked. */
    val constraint: RuleConstraintDocument,
    /** Present when the check reads a baseline. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val baseline: RuleBaselineReport? = null,
) {
    companion object {
        fun of(
            rule: Rule,
            completeness: SitesCompleteness,
            sites: RuleSites,
            others: RuleOtherOccurrences,
            baseline: RuleBaselineUse,
        ): RuleCheckReport =
            RuleCheckReport(
                rule = rule.id.value,
                result = result(completeness.state, sites, baseline),
                completeness = completeness,
                violations = sites.calls,
                functionValues = sites.functionValues,
                unclassified = sites.unclassified,
                documentationLinks = others.documentationLinks,
                importLines = others.imports,
                labels = others.labels,
                constraint = rule.constraint.document,
                baseline =
                    when (baseline) {
                        RuleBaselineUse.None -> null
                        is RuleBaselineUse.Compared -> baseline.report
                    },
            )

        private fun result(state: CompletenessState, sites: RuleSites, baseline: RuleBaselineUse): RuleResult =
            if (sites.calls.isNotEmpty() || baseline.stale()) RuleResult.VIOLATED
            else
                when (state) {
                    CompletenessState.PARTIAL -> RuleResult.NOT_PROVEN
                    CompletenessState.COMPLETE ->
                        if (sites.functionValues.isEmpty() && sites.unclassified.isEmpty()) RuleResult.PROVEN_ABSENT
                        else RuleResult.NOT_PROVEN
                }
    }
}

private fun RuleBaselineUse.stale(): Boolean =
    when (this) {
        RuleBaselineUse.None -> false
        is RuleBaselineUse.Compared -> report.differences.any { it.state == RuleBaselineState.STALE }
    }

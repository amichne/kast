package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument
import java.io.InputStream
import java.nio.file.Path
import java.time.LocalDate

/** `kast rule check FILE`: both files are admitted before Kast opens a session, so a wrong file never waits for one. */
internal fun prepareRuleCheck(
    command: PublicCliCommand.RuleCheck,
    directory: Path,
    session: (Path) -> KastDirectToolSession?,
    today: () -> LocalDate,
    reject: (PublicCliInputFailure) -> PublicPreparedOutput,
): PublicPreparedOutput {
    val rule =
        when (val read = readRule(command.file, directory)) {
            is Refinement.Rejected -> return reject(read.failure)
            is Refinement.Refined -> read.value
        }
    val baseline =
        when (val read = readBaseline(file = command.baseline, rule = rule, directory = directory, today = today)) {
            is Refinement.Rejected -> return reject(read.failure)
            is Refinement.Refined -> read.value
        }
    return prepareComposite(command.workspace, directory, session) { installed, root ->
        when (val render = command.renderer(directory, root)) {
            is Refinement.Rejected -> reject(render.failure)
            is Refinement.Refined ->
                presentRuleCheck(
                    RuleChecker(sessionSitesTool(installed), workspaceFiles(root)).check(rule, baseline),
                    render.value,
                )
        }
    }
}

internal fun readRule(file: String, directory: Path): Refinement<Rule, RuleFileFailure> =
    when (val read = readDocument(PublicCliInput.File(file), InputStream.nullInputStream(), directory)) {
        is Refinement.Rejected -> Refinement.Rejected(RuleFileFailure.Unread(read.failure))
        is Refinement.Refined -> admitRuleFile(read.value)
    }

private fun readBaseline(
    file: PublicCliBaseline,
    rule: Rule,
    directory: Path,
    today: () -> LocalDate,
): Refinement<RuleCheckBaseline, RuleBaselineFailure> =
    when (file) {
        PublicCliBaseline.None -> Refinement.Refined(RuleCheckBaseline.None)
        is PublicCliBaseline.File ->
            when (val read = readDocument(PublicCliInput.File(file.path), InputStream.nullInputStream(), directory)) {
                is Refinement.Rejected -> Refinement.Rejected(RuleBaselineFailure.Unread(read.failure))
                is Refinement.Refined ->
                    when (val admitted = RuleBaseline.admit(read.value, rule)) {
                        is Refinement.Rejected -> admitted
                        is Refinement.Refined -> Refinement.Refined(RuleCheckBaseline.Accepted(admitted.value, today()))
                    }
            }
    }

/** The calls that a check accepts. */
internal sealed interface RuleCheckBaseline {
    data object None : RuleCheckBaseline

    /** [today] is the date in UTC, so each machine gives the same answer at one time. */
    data class Accepted(val baseline: RuleBaseline, val today: LocalDate) : RuleCheckBaseline
}

/** What one occurrence of the target means for a rule against direct calls. */
internal enum class RuleOccurrence {
    DIRECT_CALL,
    /** The function as a value, such as `::f`: no direct call, but who holds the value can call the function. */
    FUNCTION_VALUE,
    IMPORT,
    DOCUMENTATION,
    LABEL,
    /** Kast proved neither a call nor one of the other forms, so the rule cannot be proven. */
    UNCLASSIFIED,
}

internal fun RuleReferenceDocument.ruleOccurrence(): RuleOccurrence =
    when (usage) {
        RelationReferenceUsageDocument.CALL -> RuleOccurrence.DIRECT_CALL
        RelationReferenceUsageDocument.FUNCTION_VALUE -> RuleOccurrence.FUNCTION_VALUE
        RelationReferenceUsageDocument.DOCUMENTATION -> RuleOccurrence.DOCUMENTATION
        RelationReferenceUsageDocument.MENTION ->
            when (context) {
                RelationReferenceContextDocument.IMPORT,
                RelationReferenceContextDocument.ALIASED_IMPORT -> RuleOccurrence.IMPORT
                RelationReferenceContextDocument.LABEL -> RuleOccurrence.LABEL
                RelationReferenceContextDocument.CODE,
                RelationReferenceContextDocument.TYPE,
                RelationReferenceContextDocument.CALLABLE_REFERENCE,
                RelationReferenceContextDocument.COMPANION,
                RelationReferenceContextDocument.FILE_ANNOTATION -> RuleOccurrence.UNCLASSIFIED
            }
    }

/** What one retained references query says about the target of a rule, before any baseline. */
internal class RuleEvidence(
    val completeness: SitesCompleteness,
    private val occurrences: Map<RuleOccurrence, List<RuleReferenceDocument>>,
) {
    operator fun get(occurrence: RuleOccurrence): List<RuleReferenceDocument> = occurrences[occurrence].orEmpty()

    /** An occurrence that Kast did not classify can be a call, so it leaves the number of calls open. */
    val callsRead: RuleCallsRead
        get() =
            when (completeness.state) {
                CompletenessState.PARTIAL -> RuleCallsRead.CONFIRMED_ONLY
                CompletenessState.COMPLETE ->
                    if (this[RuleOccurrence.UNCLASSIFIED].isEmpty()) RuleCallsRead.ALL else RuleCallsRead.CONFIRMED_ONLY
            }
}

/** Decides one rule from every page of one retained references query, so from one snapshot of the source. */
internal class RuleChecker(tool: SitesTool, files: SitesFiles) {
    private val pager = RetainedPager(tool)
    private val placement = SitesPlacement(files, pager::line)

    fun check(rule: Rule, baseline: RuleCheckBaseline): Refinement<RuleCheckReport, SitesStop> {
        val evidence =
            when (val read = evidence(rule.constraint)) {
                is Refinement.Rejected -> return read
                is Refinement.Refined -> read.value
            }
        val calls = evidence[RuleOccurrence.DIRECT_CALL]
        return when (baseline) {
            RuleCheckBaseline.None -> report(rule, evidence, violations = calls, baseline = RuleBaselineUse.None)
            is RuleCheckBaseline.Accepted ->
                when (val read = pager.ruleCalls(calls)) {
                    is Refinement.Rejected -> read
                    is Refinement.Refined -> compared(rule, evidence, calls = read.value, accepted = baseline)
                }
        }
    }

    private fun compared(
        rule: Rule,
        evidence: RuleEvidence,
        calls: List<RuleCall>,
        accepted: RuleCheckBaseline.Accepted,
    ): Refinement<RuleCheckReport, SitesStop> {
        val comparison = accepted.baseline.compare(calls, evidence.callsRead, accepted.today)
        val waived =
            when (val placed = waivedCalls(comparison.waived)) {
                is Refinement.Rejected -> return placed
                is Refinement.Refined -> placed.value
            }
        val report = accepted.baseline.report(comparison, waived, accepted.today)
        return report(
            rule,
            evidence,
            violations = comparison.violations,
            baseline = RuleBaselineUse.Compared(report),
        )
    }

    /** The baseline with which a check of the same source answers PROVEN_ABSENT, or why no baseline can do that. */
    fun baseline(rule: Rule): Refinement<RuleBaselineOutcome, SitesStop> {
        val evidence =
            when (val read = evidence(rule.constraint)) {
                is Refinement.Rejected -> return read
                is Refinement.Refined -> read.value
            }
        val calls = evidence[RuleOccurrence.DIRECT_CALL]
        val open = evidence.openReasons()
        val callers =
            if (open.isNotEmpty()) emptyList()
            else
                when (val read = pager.ruleCalls(calls)) {
                    is Refinement.Rejected -> return read
                    is Refinement.Refined -> read.value
                }
        val unnamed =
            when (val placed = unnamedCalls(callers)) {
                is Refinement.Rejected -> return placed
                is Refinement.Refined -> placed.value
            }
        val document = ruleBaselineDocument(rule, callers)
        val reasons = open + document.sizeReasons()
        if (reasons.isEmpty() && unnamed.isEmpty()) return Refinement.Refined(RuleBaselineOutcome.Written(document))
        return when (val report = report(rule, evidence, violations = calls, baseline = RuleBaselineUse.None)) {
            is Refinement.Rejected -> report
            is Refinement.Refined ->
                Refinement.Refined(RuleBaselineOutcome.Refused(RuleBaselineRefusal.of(reasons, unnamed, report.value)))
        }
    }

    private fun evidence(constraint: RuleConstraint): Refinement<RuleEvidence, SitesStop> =
        when (constraint) {
            is RuleConstraint.NoDirectCalls ->
                when (val read = pager.callersListing(directCallsAction(constraint), RuleRowDocument.serializer())) {
                    is Refinement.Rejected -> read
                    is Refinement.Refined -> Refinement.Refined(read.value.evidence())
                }
        }

    private fun CallersListing<RuleRowDocument>.evidence(): RuleEvidence =
        RuleEvidence(
            completeness = read.first.completeness(read.evidenceComplete, listingGaps()),
            occurrences =
                read.rows
                    .map { row ->
                        when (row) {
                            is RuleRowDocument.Reference -> row.occurrence
                        }
                    }
                    .groupBy { it.ruleOccurrence() },
        )

    private fun waivedCalls(calls: List<RuleWaivedReference>): Refinement<List<RuleWaivedCall>, SitesStop> {
        val waived = mutableListOf<RuleWaivedCall>()
        for (call in calls) when (val placed = placement.placeEach(listOf(call.reference))) {
            is Refinement.Rejected -> return placed
            is Refinement.Refined ->
                waived += placed.value.map { RuleWaivedCall(it, call.key.value, call.waiver.terms()) }
        }
        return Refinement.Refined(waived.sortedWith(compareBy(bySite, RuleWaivedCall::site)))
    }

    private fun unnamedCalls(calls: List<RuleCall>): Refinement<List<RuleUnnamedCall>, SitesStop> {
        val unnamed = mutableListOf<RuleUnnamedCall>()
        for (call in calls) when (val caller = call.caller) {
            is RuleCaller.Keyed -> Unit
            is RuleCaller.Unnamed ->
                when (val placed = placement.placeEach(listOf(call.reference))) {
                    is Refinement.Rejected -> return placed
                    is Refinement.Refined -> unnamed += placed.value.map { RuleUnnamedCall(it, caller.reason) }
                }
        }
        return Refinement.Refined(unnamed.sortedWith(compareBy(bySite, RuleUnnamedCall::site)))
    }

    private fun report(
        rule: Rule,
        evidence: RuleEvidence,
        violations: List<RuleReferenceDocument>,
        baseline: RuleBaselineUse,
    ): Refinement<RuleCheckReport, SitesStop> {
        val sites =
            when (val placed = placement.sites(evidence, violations)) {
                is Refinement.Rejected -> return placed
                is Refinement.Refined -> placed.value
            }
        return Refinement.Refined(
            RuleCheckReport.of(
                rule = rule,
                completeness = evidence.completeness,
                sites = sites,
                others =
                    RuleOtherOccurrences(
                        documentationLinks = evidence[RuleOccurrence.DOCUMENTATION].size,
                        imports = evidence[RuleOccurrence.IMPORT].size,
                        labels = evidence[RuleOccurrence.LABEL].size,
                    ),
                baseline = baseline,
            )
        )
    }
}

private fun SitesPlacement.sites(
    evidence: RuleEvidence,
    violations: List<RuleReferenceDocument>,
): Refinement<RuleSites, SitesStop> {
    val calls =
        when (val placed = placeEach(violations)) {
            is Refinement.Rejected -> return placed
            is Refinement.Refined -> placed.value
        }
    val functionValues =
        when (val placed = placeEach(evidence[RuleOccurrence.FUNCTION_VALUE])) {
            is Refinement.Rejected -> return placed
            is Refinement.Refined -> placed.value
        }
    return when (val unclassified = placeEach(evidence[RuleOccurrence.UNCLASSIFIED])) {
        is Refinement.Rejected -> unclassified
        is Refinement.Refined -> Refinement.Refined(RuleSites(calls, functionValues, unclassified.value))
    }
}

private fun SitesPlacement.placeEach(occurrences: List<RuleReferenceDocument>): Refinement<List<SitesSite>, SitesStop> {
    val sites = mutableListOf<SitesSite>()
    for (reference in occurrences) {
        val placed =
            when (val read = placeWithText(reference.occurrence)) {
                is Refinement.Rejected -> return read
                is Refinement.Refined -> read.value
            }
        sites +=
            SitesSite(
                file = reference.occurrence.file,
                line = placed.line,
                context = reference.context,
                column = placed.column,
                text = placed.text,
            )
    }
    return Refinement.Refined(sites.sortedWith(bySite))
}

/**
 * The references of the target in the scope of the rule. The query accepts a partial answer, because one confirmed call
 * violates the rule whatever Kast did not read. The report keeps the gaps, so a partial answer never proves absence.
 */
internal fun directCallsAction(constraint: RuleConstraint.NoDirectCalls): CliAction {
    val scope = constraint.document.scope
    return CliAction.Run(
        source =
            CliSource.DeclarationKey(
                constraint.target.key.value,
                constraint.document.target.scope?.let(::targetDirectory),
            ),
        steps =
            listOf(
                CliExpandRelation(
                    CliRelation.REFERENCES,
                    CliSourceDomain(
                        sourceSets = scope.sourceSet?.let(::listOf),
                        directory = scope.directory,
                        sourcePolicy = scope.sourcePolicy,
                        generatedSources = scope.generatedSources,
                    ),
                )
            ),
        terminalStep = CliTerminal.Emit(CliOutput.Occurrences),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
        acceptedCompleteness = CliAcceptedCompleteness.PARTIAL,
    )
}

private fun targetDirectory(scope: RuleTargetScopeDocument): CliDirectory =
    CliDirectory(scope.directory, scope.sourceSet?.let(::listOf))

internal fun RuleCheckReport.json(): String = sitesReportJson.encodeToString(RuleCheckReport.serializer(), this)

internal fun SarifLog.json(): String = sitesReportJson.encodeToString(SarifLog.serializer(), this)

/** A check that stops prints its refusal in each format, because a report without results reads as a pass. */
internal fun presentRuleCheck(
    outcome: Refinement<RuleCheckReport, SitesStop>,
    render: (RuleCheckReport) -> String = RuleCheckReport::json,
): PublicPreparedOutput =
    when (outcome) {
        is Refinement.Rejected -> presentSites(outcome.failure)
        is Refinement.Refined -> {
            val report = outcome.value
            PublicPreparedOutput(
                render(report),
                report.result.exit,
                answer = report.answer(),
            )
        }
    }

/** A filter reads each result. The exit status keeps the result, whatever the filter selects. */
private fun RuleCheckReport.answer(): PublicSemanticAnswer =
    when (completeness.state) {
        CompletenessState.PARTIAL -> PublicSemanticAnswer.PARTIAL
        CompletenessState.COMPLETE ->
            when (result) {
                RuleResult.PROVEN_ABSENT -> PublicSemanticAnswer.ABSENT
                RuleResult.VIOLATED -> PublicSemanticAnswer.FINDING
                RuleResult.NOT_PROVEN -> PublicSemanticAnswer.FINDING
            }
    }

/** The order of the source: by file, then by line and column. */
private val bySite: Comparator<SitesSite> =
    compareBy(byCodePoint, SitesSite::file).thenBy(SitesSite::line).thenBy { it.column ?: 0 }

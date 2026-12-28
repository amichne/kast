package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.RuleWaiverTerms
import java.io.IOException
import java.net.URI
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

/** What `kast rule check` prints. */
internal enum class RuleReportFormat(val spelling: String) {
    JSON("json"),
    SARIF("sarif"),
}

/** The files that a check reads beside the source, as places in a SARIF report. */
internal data class RuleSarifFiles(val rule: SarifArtifactLocation, val baseline: RuleSarifBaseline)

internal sealed interface RuleSarifBaseline {
    data object None : RuleSarifBaseline

    data class File(val location: SarifArtifactLocation) : RuleSarifBaseline
}

/** Why Kast does not write a SARIF report: a viewer finds no file outside the workspace. */
internal enum class RuleSarifFailure(val option: String) : PublicCliInputFailure {
    RULE_OUTSIDE_WORKSPACE("FILE"),
    BASELINE_OUTSIDE_WORKSPACE("--baseline"),
}

/** How the command prints a report, before the check runs. */
internal fun PublicCliCommand.RuleCheck.renderer(
    directory: Path,
    root: Path,
): Refinement<(RuleCheckReport) -> String, RuleSarifFailure> =
    when (format) {
        RuleReportFormat.JSON -> Refinement.Refined(RuleCheckReport::json)
        RuleReportFormat.SARIF ->
            when (val files = sarifFiles(directory, root)) {
                is Refinement.Rejected -> files
                is Refinement.Refined -> Refinement.Refined { report -> report.sarif(files.value).json() }
            }
    }

private fun PublicCliCommand.RuleCheck.sarifFiles(
    directory: Path,
    root: Path,
): Refinement<RuleSarifFiles, RuleSarifFailure> {
    val rule =
        when (val place = sarifFile(file, directory, root)) {
            RuleSarifPlace.Outside -> return Refinement.Rejected(RuleSarifFailure.RULE_OUTSIDE_WORKSPACE)
            is RuleSarifPlace.Inside -> place.location
        }
    return when (baseline) {
        PublicCliBaseline.None -> Refinement.Refined(RuleSarifFiles(rule, RuleSarifBaseline.None))
        is PublicCliBaseline.File ->
            when (val place = sarifFile(baseline.path, directory, root)) {
                RuleSarifPlace.Outside -> Refinement.Rejected(RuleSarifFailure.BASELINE_OUTSIDE_WORKSPACE)
                is RuleSarifPlace.Inside ->
                    Refinement.Refined(RuleSarifFiles(rule, RuleSarifBaseline.File(place.location)))
            }
    }
}

internal sealed interface RuleSarifPlace {
    data object Outside : RuleSarifPlace

    data class Inside(val location: SarifArtifactLocation) : RuleSarifPlace
}

/** The place of [file], which is named against [directory], in the workspace at [root]. */
internal fun sarifFile(file: String, directory: Path, root: Path): RuleSarifPlace {
    val named = directory.resolve(file).normalize()
    // The root has no symbolic link in its name. A file that is gone since Kast read it keeps the name of the user.
    val path =
        try {
            named.toRealPath()
        } catch (_: IOException) {
            named
        }
    return if (path.startsWith(root)) RuleSarifPlace.Inside(sarifWorkspaceFile(root.relativize(path).joinToString("/")))
    else RuleSarifPlace.Outside
}

/** A path relative to the workspace root with `/`. A colon in its first part would read as the scheme of a URI. */
private fun sarifWorkspaceFile(path: String): SarifArtifactLocation {
    val uri = URI(null, null, "/$path", null).toASCIIString().removePrefix("/").replace(":", "%3A")
    return SarifArtifactLocation(uri)
}

/**
 * The report as SARIF. It has a result without a suppression unless [RuleCheckReport.result] is PROVEN_ABSENT, because
 * a viewer reads an empty list as a pass.
 */
internal fun RuleCheckReport.sarif(files: RuleSarifFiles): SarifLog {
    val finding = RuleSarifRule(rule, 0)
    val open = RuleSarifRule("$rule.not-proven", 1)
    val waived = RuleSarifRule("$rule.waived", 2)
    val target =
        when (constraint) {
            is RuleConstraintDocument.NoDirectCalls -> constraint.target.declarationKey
        }
    return SarifLog(
        schema = "https://json.schemastore.org/sarif-2.1.0.json",
        version = "2.1.0",
        runs =
            listOf(
                SarifRun(
                    tool = SarifTool(driver(finding, open, waived, target)),
                    automationDetails = SarifAutomationDetails("kast-rule-check/$rule/"),
                    invocations = listOf(SarifInvocation(executionSuccessful = true, exitCode = result.exit.code)),
                    originalUriBaseIds =
                        SarifUriBases(SarifUriBase(SarifMessage.of("The root directory of the workspace."))),
                    columnKind = SarifColumnKind.UTF16_CODE_UNITS,
                    results =
                        violations.map { finding.error("Direct call of $target.", it.sarif()) } +
                            differences(files.baseline, finding, open) +
                            openResults(open, files.rule) +
                            waivedResults(waived, target),
                    properties = SarifRunProperties(result),
                )
            ),
    )
}

/** One entry of the rule list of a run. */
private data class RuleSarifRule(val id: String, val index: Int) {
    fun error(text: String, location: SarifLocation) =
        SarifResult(
            ruleId = id,
            ruleIndex = index,
            level = SarifLevel.ERROR,
            message = SarifMessage.of(text),
            locations = listOf(location),
        )

    /** A result about [file] as a whole. Each text there is an alert of its own, although all have the first line. */
    fun error(text: String, file: SarifArtifactLocation) =
        error(text, SarifLocation(SarifPhysicalLocation(file, SarifRegion(startLine = 1))))
            .copy(partialFingerprints = SarifFingerprints(sha256(text)))
}

private fun sha256(text: String): String =
    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()))

private fun driver(finding: RuleSarifRule, open: RuleSarifRule, waived: RuleSarifRule, target: String) =
    SarifDriver(
        name = "Kast",
        informationUri = "https://github.com/amichne/kast",
        rules =
            listOf(
                SarifRuleDescriptor(
                    id = finding.id,
                    shortDescription = SarifMessage.of("No source in the scope of the rule calls $target directly."),
                    help = SarifMessage.of("Remove the call, or accept it in the baseline of the rule."),
                    defaultConfiguration = SarifConfiguration(SarifLevel.ERROR),
                ),
                SarifRuleDescriptor(
                    id = open.id,
                    shortDescription = SarifMessage.of("Kast proves that no call violates the rule ${finding.id}."),
                    help = SarifMessage.of("This is not a pass. Kast could not read, classify or follow each use."),
                    defaultConfiguration = SarifConfiguration(SarifLevel.ERROR),
                ),
                SarifRuleDescriptor(
                    id = waived.id,
                    shortDescription = SarifMessage.of("A waiver accepts a call that the rule ${finding.id} forbids."),
                    help = SarifMessage.of("After the last day of the waiver, the call violates the rule."),
                    defaultConfiguration = SarifConfiguration(SarifLevel.NOTE),
                ),
            ),
    )

/** What keeps the rule from a proof. */
private fun RuleCheckReport.openResults(open: RuleSarifRule, file: SarifArtifactLocation): List<SarifResult> =
    when (completeness.state) {
        CompletenessState.COMPLETE -> emptyList()
        CompletenessState.PARTIAL ->
            listOf(open.error("Not proven: Kast could not read all the source in the scope.", file))
    } +
        functionValues.map {
            open.error("Not proven: the code that gets this function value can call it.", it.sarif())
        } +
        unclassified.map { open.error("Not proven: Kast cannot say if this is a call.", it.sarif()) }

private fun RuleCheckReport.differences(
    file: RuleSarifBaseline,
    finding: RuleSarifRule,
    open: RuleSarifRule,
): List<SarifResult> =
    when (file) {
        RuleSarifBaseline.None -> emptyList()
        is RuleSarifBaseline.File -> baseline?.differences.orEmpty().map { it.result(file.location, finding, open) }
    }

private fun RuleBaselineDifference.result(
    file: SarifArtifactLocation,
    finding: RuleSarifRule,
    open: RuleSarifRule,
): SarifResult {
    val counts = "$declarationKey has $found of the $calls accepted calls"
    return when (state) {
        RuleBaselineState.STALE -> finding.error("Stale: $counts. Lower the number or remove the entry.", file)
        RuleBaselineState.EXCEEDED -> finding.error("Exceeded: $counts.", file)
        RuleBaselineState.EXPIRED ->
            finding.error("Expired: $counts.${waiver?.let { " ${it.sentence()}" }.orEmpty()}", file)
        RuleBaselineState.NOT_CONFIRMED -> open.error("Not proven: $counts. A call can be missing.", file)
    }
}

/**
 * GitHub does not read suppressions, so a waived call is also only a note. It has its own rule, because a person can
 * dismiss the note, and the violation after the last day must be a new alert.
 */
private fun RuleCheckReport.waivedResults(waived: RuleSarifRule, target: String): List<SarifResult> =
    baseline?.waived?.calls.orEmpty().map { call ->
        SarifResult(
            ruleId = waived.id,
            ruleIndex = waived.index,
            level = SarifLevel.NOTE,
            message = SarifMessage.of("Waived call of $target. ${call.waiver.sentence()}"),
            locations = listOf(call.site.sarif()),
            suppressions =
                listOf(
                    SarifSuppression(
                        kind = SarifSuppressionKind.EXTERNAL,
                        status = SarifSuppressionStatus.ACCEPTED,
                        justification = call.waiver.sentence(),
                    )
                ),
        )
    }

private fun RuleWaiverTerms.sentence(): String = "Waiver of $owner until $expires: $reason"

private fun SitesSite.sarif() =
    SarifLocation(SarifPhysicalLocation(sarifWorkspaceFile(file), SarifRegion(line, column?.plus(1))))

package io.github.amichne.kast.cli.publicshell

import com.networknt.schema.InputFormat
import com.networknt.schema.Schema
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** `--format sarif` is a view of the report. A viewer that reads only its results never sees a false pass. */
internal class PublicRuleSarifTest : RuleBaselineCase() {
    private val value =
        reference(
            text = "::save",
            usage = RelationReferenceUsageDocument.FUNCTION_VALUE,
            context = RelationReferenceContextDocument.CALLABLE_REFERENCE,
        )
    private val unclassified = reference("save(\"2\")", MENTION, TWICE)

    @Test
    fun `a report has an open result unless the rule is proven`() {
        val after = LAST_DAY.plusDays(1)
        val reports =
            listOf(
                check(page(*old), ONCE, TWICE) to RuleResult.PROVEN_ABSENT,
                check(accepted(WAIVED), page(*old), ONCE, TWICE) to RuleResult.PROVEN_ABSENT,
                check(accepted(WAIVED, after), page(*old), ONCE, TWICE) to RuleResult.VIOLATED,
                check(page(old[0]), ONCE) to RuleResult.VIOLATED,
                check(RuleCheckBaseline.None, page(old[0])) to RuleResult.VIOLATED,
                check(RuleCheckBaseline.None, SitesReplyFixtures.partialAnswer(old[0])) to RuleResult.VIOLATED,
                check(RuleCheckBaseline.None, page()) to RuleResult.PROVEN_ABSENT,
                check(RuleCheckBaseline.None, page(value)) to RuleResult.NOT_PROVEN,
                check(RuleCheckBaseline.None, page(unclassified)) to RuleResult.NOT_PROVEN,
                check(SitesReplyFixtures.partialAnswer(*old), ONCE, TWICE) to RuleResult.NOT_PROVEN,
            )
        for ((report, result) in reports) {
            assertEquals(result, report.result)
            val run = report.run()
            val open = run.results.filter { it.suppressions.isEmpty() }
            assertEquals(result == RuleResult.PROVEN_ABSENT, open.isEmpty(), "$result: ${run.results}")
            assertTrue(open.all { it.level == SarifLevel.ERROR && it.locations.size == 1 })
            assertEquals(result, run.properties.result)
            assertEquals(result.exit.code, run.invocations.single().exitCode)
            assertValid(report.sarif(PLACES).json())
        }
    }

    @Test
    fun `a call has its line and a column that counts from 1`() {
        val result = check(RuleCheckBaseline.None, page(old[1])).run().results.single()

        assertEquals("no-direct-save", result.ruleId)
        assertEquals("Direct call of v1:function:shop.save:(kotlin.String).", result.message.text)
        assertEquals(
            SarifPhysicalLocation(
                SarifArtifactLocation("app/src/main/kotlin/Use.kt"),
                SarifRegion(startLine = 3, startColumn = 15),
            ),
            result.locations.single().physicalLocation,
        )
    }

    @Test
    fun `what keeps a rule open has a rule of its own`() {
        val partial = check(RuleCheckBaseline.None, SitesReplyFixtures.partialAnswer(value)).run()

        assertEquals(
            listOf("no-direct-save", "no-direct-save.not-proven", "no-direct-save.waived"),
            partial.tool.driver.rules.map { it.id },
        )
        assertEquals(listOf("no-direct-save.not-proven"), partial.results.map { it.ruleId }.distinct())
        assertEquals(listOf(1), partial.results.map { it.ruleIndex }.distinct())
        assertEquals(
            listOf("rules/save.json", "app/src/main/kotlin/Use.kt"),
            partial.results.map { it.locations.single().physicalLocation.artifactLocation.uri },
        )
    }

    @Test
    fun `a waived call is a suppressed note and an expired waiver names its owner`() {
        val terms = "Waiver of team-orders until 2027-03-31: The new writer has no batch call yet."
        val waived = check(accepted(WAIVED), page(*old), ONCE, TWICE).run().results
        assertEquals(listOf(SarifLevel.NOTE, SarifLevel.NOTE), waived.map { it.level })
        assertEquals(listOf(terms, terms), waived.map { it.suppressions.single().justification })
        assertEquals(listOf("no-direct-save.waived" to 2), waived.map { it.ruleId to it.ruleIndex }.distinct())

        val after = check(accepted(WAIVED, LAST_DAY.plusDays(1)), page(*old), ONCE, TWICE).run().results
        assertEquals(listOf("no-direct-save"), after.map { it.ruleId }.distinct())
        val expired = after.last()
        assertTrue(expired.message.text.startsWith("Expired: ") && expired.message.text.endsWith(terms))
        assertEquals("rules/save.baseline.json", expired.uri())
    }

    @Test
    fun `each difference from the baseline is an alert of its own`() {
        val twice = check(page(*old, call("save(\"4\")", TWICE)), ONCE, TWICE)
        val both = check(page(old[1]), TWICE).run().results
        val more = twice.run().results.filter { it.partialFingerprints != null }

        assertEquals(setOf("rules/save.baseline.json"), (both + more).map { it.uri() }.toSet())
        assertEquals(3, (both + more).map { it.partialFingerprints }.distinct().size)
        assertEquals(both, check(page(old[1]), TWICE).run().results)
        assertTrue(
            twice.run().results.any { it.uri() == "app/src/main/kotlin/Use.kt" && it.partialFingerprints == null }
        )
    }

    @Test
    fun `a brace in a text is not a placeholder`() {
        val braces = WAIVED.replace("batch call", "{0} call")
        val note = check(accepted(braces), page(*old), ONCE, TWICE).run().results.first()

        assertTrue("no {{0}} call" in note.message.text, note.message.text)
        assertTrue("no {0} call" in note.suppressions.single().justification)
    }

    @Test
    fun `a rule file or a baseline outside the workspace gives no SARIF`(@TempDir temporary: Path) {
        val root = Files.createDirectories(temporary.toRealPath().resolve("shop"))
        fun failure(file: String, baseline: PublicCliBaseline, format: RuleReportFormat = RuleReportFormat.SARIF) =
            when (
                val renderer =
                    PublicCliCommand.RuleCheck(
                            workspace = PublicCliWorkspace.Current,
                            file = file,
                            baseline = baseline,
                            format = format,
                        )
                        .renderer(root, root)
            ) {
                is Refinement.Rejected -> renderer.failure
                is Refinement.Refined -> null
            }

        assertEquals(RuleSarifFailure.RULE_OUTSIDE_WORKSPACE, failure("../r.json", PublicCliBaseline.None))
        assertEquals(
            RuleSarifFailure.BASELINE_OUTSIDE_WORKSPACE,
            failure("r.json", PublicCliBaseline.File("../b.json")),
        )
        assertNull(failure("r.json", PublicCliBaseline.File("b.json")))
        assertNull(failure("../r.json", PublicCliBaseline.None, RuleReportFormat.JSON))
        for (refused in RuleSarifFailure.entries) {
            val said = mutableListOf<String>()
            assertEquals(2, rejectInput(refused, said::add).exit.code)
            assertTrue("$refused" in said.single() && refused.option in said.single(), said.single())
        }
    }

    @Test
    fun `a check that stops prints its refusal and no report`() {
        val stop = Refinement.Rejected(SitesStop.Refused(SitesRefusalReason.CALLER_KEYS_PARTIAL))
        val refused = presentRuleCheck(stop) { it.sarif(PLACES).json() }
        assertEquals(10, refused.exit.code)
        assertTrue("CALLER_KEYS_PARTIAL" in refused.text && "results" !in refused.text, refused.text)
    }

    @Test
    fun `a file has a URI below the workspace root`(@TempDir temporary: Path) {
        val root = Files.createDirectories(temporary.toRealPath().resolve("shop"))
        val rules = Files.createDirectories(root.resolve("my rules"))
        Files.createFile(rules.resolve("a:é.json"))
        Files.createFile(root.resolveSibling("outside.json"))
        val link = Files.createSymbolicLink(root.resolveSibling("link"), root)

        val named = RuleSarifPlace.Inside(SarifArtifactLocation("my%20rules/a%3A%C3%A9.json"))
        assertEquals(named, sarifFile("a:é.json", rules, root))
        assertEquals(named, sarifFile("my rules/a:é.json", link, root))
        assertEquals(RuleSarifPlace.Outside, sarifFile("../outside.json", root, root))
    }

    @Test
    fun `the command takes json or sarif`() {
        for (format in RuleReportFormat.entries) assertEquals(
            Refinement.Refined(
                PublicCliCommand.RuleCheck(
                    workspace = PublicCliWorkspace.Current,
                    file = "r.json",
                    baseline = PublicCliBaseline.None,
                    format = format,
                )
            ),
            parsePublicCliArguments(listOf("rule", "check", "r.json", "--format", format.spelling)),
        )
        assertTrue(parsePublicCliArguments(listOf("rule", "check", "r.json", "--format", "xml")) is Refinement.Rejected)
        assertPublished("rule.check", check(RuleCheckBaseline.None, page(value)).sarif(PLACES).json())
    }

    private fun RuleCheckReport.run(): SarifRun = sarif(PLACES).runs.single()

    private fun SarifResult.uri(): String = locations.single().physicalLocation.artifactLocation.uri

    private fun assertValid(text: String) {
        val problems = standard.validate(text, InputFormat.JSON).toList()
        assertEquals(emptyList<Any>(), problems, text)
    }

    private companion object {
        val WAIVED = RuleFixtures.text("rule-baseline", "waived")
        val PLACES =
            RuleSarifFiles(
                rule = SarifArtifactLocation("rules/save.json"),
                baseline = RuleSarifBaseline.File(SarifArtifactLocation("rules/save.baseline.json")),
            )
        /** The schema of the standard, from https://json.schemastore.org/sarif-2.1.0.json. */
        val standard: Schema =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7)
                .getSchema(RuleFixtures.text("rule-sarif", "sarif-2.1.0.schema"))
    }
}

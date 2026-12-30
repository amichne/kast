package io.github.amichne.kast.cli.publicshell

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.cli.declarationKeyRejection
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.fixtureValue
import io.github.amichne.kast.cli.rpc.recipeResult
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclarationKeyRejectionReason
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument.ALIASED_IMPORT
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument.CALLABLE_REFERENCE
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument.CODE
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument.IMPORT
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument.LABEL
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.CALL
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.DOCUMENTATION
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.FUNCTION_VALUE
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument.MENTION
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** One rule file and the replies of Kast decide VIOLATED, PROVEN_ABSENT or NOT_PROVEN. */
class PublicRuleCheckTest {
    private val rule = (admitRuleFile(Json.parseToJsonElement(RULE).jsonObject) as Refinement.Refined).value
    private val action = directCallsAction(rule.constraint as RuleConstraint.NoDirectCalls)

    @Test
    fun `complete evidence without a direct call proves the rule and still accounts for each occurrence`() {
        val report =
            check(
                page(
                    row("import", IMPORT),
                    row("import", ALIASED_IMPORT),
                    row("/** [save]", usage = DOCUMENTATION),
                    row("return@save", LABEL),
                )
            )

        assertEquals(RuleResult.PROVEN_ABSENT, report.result)
        assertEquals(CompletenessState.COMPLETE, report.completeness.state)
        assertEquals(emptyList<SitesSite>(), report.violations)
        assertEquals(emptyList<SitesSite>(), report.functionValues)
        assertEquals(Triple(2, 1, 1), Triple(report.importLines, report.documentationLinks, report.labels))
    }

    @Test
    fun `two calls on one line are two violations`() {
        val report = check(page(row("save(\"b\")", usage = CALL), row("save(\"a\")", usage = CALL)))

        assertEquals(RuleResult.VIOLATED, report.result)
        assertEquals(CompletenessState.COMPLETE, report.completeness.state)
        val line = "fun twice() { save(\"a\"); save(\"b\") }"
        assertEquals(
            listOf(
                SitesSite(file = FILE, line = 3, context = CODE, column = line.indexOf("save(\"a\")"), text = line),
                SitesSite(file = FILE, line = 3, context = CODE, column = line.indexOf("save(\"b\")"), text = line),
            ),
            report.violations,
        )
    }

    @Test
    fun `one confirmed call violates the rule on a partial read`() {
        for (partial in
            listOf(
                SitesReplyFixtures.partialAnswer(row("save(\"a\")", usage = CALL)),
                SitesReplyFixtures.qualified(row("save(\"a\")", usage = CALL)),
            )) {
            val report = check(partial)
            assertEquals(RuleResult.VIOLATED, report.result)
            assertEquals(CompletenessState.PARTIAL, report.completeness.state)
            assertTrue(report.completeness.gaps.isNotEmpty())
        }
    }

    @Test
    fun `a partial read without a call proves nothing`() {
        for (partial in
            listOf(
                SitesReplyFixtures.partialAnswer(row("import", IMPORT)),
                SitesReplyFixtures.qualified(row("import", IMPORT)),
            )) {
            val report = check(partial)
            assertEquals(RuleResult.NOT_PROVEN, report.result)
            assertTrue(report.completeness.gaps.isNotEmpty())
        }
    }

    @Test
    fun `a code occurrence that is not a proven call keeps complete evidence from a proof`() {
        val report = check(page(row("save(\"a\")", usage = MENTION)))

        assertEquals(RuleResult.NOT_PROVEN, report.result)
        assertEquals(CompletenessState.COMPLETE, report.completeness.state)
        assertEquals(listOf(3), report.unclassified.map { it.line })
    }

    @Test
    fun `a callable reference is no violation and keeps complete evidence from a proof`() {
        val report = check(page(row("::save", CALLABLE_REFERENCE, FUNCTION_VALUE)))

        assertEquals(RuleResult.NOT_PROVEN, report.result)
        assertEquals(CompletenessState.COMPLETE, report.completeness.state)
        assertEquals(emptyList<SitesSite>(), report.violations)
        assertEquals(listOf("fun reference() = use(::save)"), report.functionValues.map { it.text })
    }

    @Test
    fun `a call on a later page violates the rule`() {
        val (first, last) = SitesReplyFixtures.pages(row("import", IMPORT), row("save(\"a\")", usage = CALL))
        val cursor = QueryResultCursor.parse(1).fixtureValue()
        val tool = ScriptedSites(action to first, rowsAction(recipeResult.value, cursor) to last)

        val report = (RuleChecker(tool, files).check(rule, RuleCheckBaseline.None) as Refinement.Refined).value

        tool.assertConsumed()
        assertEquals(RuleResult.VIOLATED, report.result)
    }

    @Test
    fun `each result has its own exit status and a filter can read each one`() {
        val violated = presentRuleCheck(run(page(row("save(\"a\")", usage = CALL))))
        assertEquals(12, violated.exit.code)
        assertEquals(PublicSemanticAnswer.FINDING, violated.answer)
        val absent = presentRuleCheck(run(page(row("import", IMPORT))))
        assertEquals(0, absent.exit.code)
        val open = presentRuleCheck(run(SitesReplyFixtures.partialAnswer(row("import", IMPORT))))
        assertEquals(10, open.exit.code)
        assertEquals(PublicSemanticAnswer.PARTIAL, open.answer)
        val unclassified = presentRuleCheck(run(page(row("save(\"a\")", usage = MENTION))))
        assertEquals(10, unclassified.exit.code)
        assertEquals(PublicSemanticAnswer.FINDING, unclassified.answer)
    }

    @Test
    fun `a key that selects no single function has no result and names its reason`() {
        val expected =
            mapOf(
                DeclarationKeyRejectionReason.NOT_FOUND to 2,
                DeclarationKeyRejectionReason.AMBIGUOUS to 2,
                DeclarationKeyRejectionReason.SCOPE_WITHOUT_LIBRARIES to 2,
                DeclarationKeyRejectionReason.SEARCH_INCOMPLETE to 10,
                DeclarationKeyRejectionReason.DECLARATION_WITHOUT_KEY to 10,
            )
        for ((reason, exit) in expected) {
            val projected =
                CanonicalQueryCliDocuments.project(OperationOutcome.Rejected(declarationKeyRejection(reason)))
            val document =
                Json.parseToJsonElement((projected as ProjectedOperationOutcome.Rejected).document.value).jsonObject
            val prepared = presentRuleCheck(run(ToolRpcReply.RejectedDocument(document)))
            assertEquals(exit, prepared.exit.code, reason.name)
            assertTrue(reason.name in prepared.text, prepared.text)
            assertFalse("\"result\"" in prepared.text, prepared.text)
        }
    }

    @Test
    fun `the query of a rule equals the flags of a query from the key`() {
        val argv =
            listOf("query", "--key", "v1:function:shop.save:(kotlin.String)", "--in", "shop", "--source-set", "main") +
                listOf("--relation", "references", "--relation-in", "app", "--relation-source-set", "main") +
                listOf("--relation-sources=production", "--relation-generated=include", "--output", "occurrences") +
                listOf("--retain", "--max-returned-bytes", "16000000", "--max-results", "1000") +
                listOf("--accepted-completeness=partial")
        val lexed = (lexPublicCliArguments(argv) as Refinement.Refined).value
        assertEquals(
            lowerFlags(PublicCliCommandId.QUERY, lexed),
            Refinement.Refined(flagJson.encodeToJsonElement(CliEnvelope.serializer(), CliEnvelope(action))),
        )
    }

    @Test
    fun `the published output schema admits a report and refuses an unknown result`() {
        val described = preparePublicCli(listOf("describe", "rule.check", "--section", "output"), none, Path.of("/"))
        val schema = Json.parseToJsonElement(described.text).jsonObject.getValue("content")
        val validator = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema("$schema")
        for (reply in listOf(page(row("save(\"a\")", usage = CALL)), page(row("import", IMPORT)))) {
            val text = presentRuleCheck(run(reply)).text
            assertEquals(emptyList<Any>(), validator.validate(text, InputFormat.JSON).toList())
            val unknown = text.replace(Regex("\"result\":\"[A-Z_]+\""), "\"result\":\"PASSED\"")
            assertTrue(validator.validate(unknown, InputFormat.JSON).isNotEmpty())
        }
    }

    @Test
    fun `the published input schema admits the example, and the example is a rule`() {
        val described = preparePublicCli(listOf("describe", "rule.check", "--section", "input"), none, Path.of("/"))
        val schema = Json.parseToJsonElement(described.text).jsonObject.getValue("content")
        val validator = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema("$schema")
        for (document in listOf(ruleFileExample().value.toString(), RULE)) {
            assertEquals(emptyList<Any>(), validator.validate(document, InputFormat.JSON).toList())
            assertTrue(admitRuleFile(Json.parseToJsonElement(document).jsonObject) is Refinement.Refined)
        }
    }

    @Test
    fun `the public query contract admits the query of a rule`() {
        for (document in listOf(RULE, ruleFileExample().value.toString())) {
            val admitted = (admitRuleFile(Json.parseToJsonElement(document).jsonObject) as Refinement.Refined).value
            val run = directCallsAction(admitted.constraint as RuleConstraint.NoDirectCalls)
            val arguments = flagJson.encodeToJsonElement(CliEnvelope.serializer(), CliEnvelope(run))
            assertTrue(PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, arguments) is Refinement.Refined)
        }
    }

    @Test
    fun `a file that is not a rule names its problem and opens no session`(@TempDir directory: Path) {
        val key = "v1:function:shop.save:(kotlin.String)"
        val cases =
            listOf(
                fixture("list") to "MALFORMED_RULE_FILE",
                RULE.replace("\"format\": 1,", "") to "MALFORMED_RULE_FILE",
                RULE.replace("\"format\": 1,", "\"format\": 1, \"owner\": \"x\",") to "MALFORMED_RULE_FILE",
                RULE.replace("NO_DIRECT_CALLS", "NO_CALLS") to "MALFORMED_RULE_FILE",
                RULE.replace("\"generated_sources\": \"INCLUDE\",", "") to "MALFORMED_RULE_FILE",
                RULE.replace("\"format\": 1", "\"format\": 2, \"later\": true") to "UNSUPPORTED_RULE_FORMAT",
                RULE.replace("no-direct-save", "No Direct Save") to "INVALID_RULE_ID",
                RULE.replace(key, "v1:function:shop.save") to "INVALID_DECLARATION_KEY (INVALID_SIGNATURE)",
                RULE.replace(key, "exact:v5:T") to "INVALID_DECLARATION_KEY (UNSUPPORTED_VERSION)",
                RULE.replace(key, "v1:class:shop.Order") to "RULE_TARGET_NOT_A_FUNCTION",
                RULE.replace(key, "v1:property:shop.total") to "RULE_TARGET_NOT_A_FUNCTION",
                RULE.replace(key, "v1:library:java_method:java.util.List.size:()") to "RULE_TARGET_HAS_TWO_NAMES",
                RULE.replace(key, "v1:library:java_method:java.util.concurrent.atomic.AtomicInteger.get:()") to
                    "RULE_TARGET_HAS_TWO_NAMES",
                RULE.replace(key, "v1:constructor:shop.Order:()") to "RULE_TARGET_IS_A_CONSTRUCTOR",
                RULE.replace(key, "v1:function:shop.Order.toString:()") to "RULE_TARGET_CONVERTS_TO_STRING",
                RULE.replace(key, "v1:function:shop.Order.hashCode:()") to "RULE_TARGET_COMPARES_VALUES",
            )
        for ((content, expected) in cases) {
            Files.writeString(directory.resolve("rule.json"), content)
            val (output, diagnostic) = reject(directory, "rule.json")
            assertEquals(PublicShellExit.INPUT, output.exit, expected)
            assertTrue(expected in diagnostic, "$expected: $diagnostic")
        }
        val (output, diagnostic) = reject(directory, "absent.json")
        assertEquals(PublicShellExit.IO, output.exit)
        assertTrue("RULE_FILE_UNREADABLE" in diagnostic, diagnostic)
    }

    @Test
    fun `the command takes one file and no flag of a query`() {
        val command =
            PublicCliCommand.RuleCheck(PublicCliWorkspace.Selected("shop"), "rules/save.json", PublicCliBaseline.None)
        assertEquals(
            Refinement.Refined(command),
            parsePublicCliArguments(listOf("rule", "check", "rules/save.json", "--workspace", "shop", "--json")),
        )
        for (words in listOf(listOf("rule", "check"), listOf("rule", "check", "a.json", "b.json"))) assertEquals(
            Refinement.Rejected(PublicCliInvocationFailure.RULE_FILE_REQUIRED),
            parsePublicCliArguments(words),
        )
        assertTrue(parsePublicCliArguments(listOf("rule", "check", "a.json", "--name", "save")) is Refinement.Rejected)
    }

    private fun reject(directory: Path, file: String): Pair<PublicPreparedOutput, String> {
        val diagnostics = StringBuilder()
        val output =
            preparePublicCli(
                argv = listOf("rule", "check", file, "--json"),
                input = none,
                directory = directory,
                session = { _ -> error("A rejected rule opened a session") },
                diagnostic = { diagnostics.append(it) },
            )
        return output to diagnostics.toString()
    }

    private fun check(reply: ToolRpcReply): RuleCheckReport = (run(reply) as Refinement.Refined).value

    private fun run(reply: ToolRpcReply): Refinement<RuleCheckReport, SitesStop> {
        val tool = ScriptedSites(action to reply)
        return RuleChecker(tool, files).check(rule, RuleCheckBaseline.None).also { tool.assertConsumed() }
    }

    private fun page(vararg rows: QueryResultItemDocument) = SitesReplyFixtures.page(*rows)

    /** The occurrence at the first place that holds [text]. */
    private fun row(
        text: String,
        context: RelationReferenceContextDocument = CODE,
        usage: RelationReferenceUsageDocument = MENTION,
    ) = SitesReplyFixtures.reference(file = FILE, start = SOURCE.indexOf(text), context = context, usage = usage)

    private val files = SitesFiles { name -> SOURCE.toByteArray().takeIf { name == FILE } }
    private val none: InputStream = InputStream.nullInputStream()
}

private const val FILE = "app/src/main/kotlin/Use.kt"

private val SOURCE =
    """
    import shop.save
    /** [save] */
    fun twice() { save("a"); save("b") }
    fun reference() = use(::save)
    fun label() = save { return@save }
    """
        .trimIndent()

private val RULE = fixture("no-direct-save")

private fun fixture(name: String): String =
    checkNotNull(PublicRuleCheckTest::class.java.getResourceAsStream("/rule-file/$name.json")) { "No fixture $name" }
        .use { it.readBytes().decodeToString() }

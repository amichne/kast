package io.github.amichne.kast.cli.publicshell

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures
import io.github.amichne.kast.cli.rpc.SitesReplyFixtures.heldBy
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.QueryExactFailureDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceOwnershipDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument
import java.io.InputStream
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** A committed baseline accepts exact numbers of old calls, and `kast rule baseline` prints the first one. */
class PublicRuleBaselineTest {
    private val rule =
        (admitRuleFile(Json.parseToJsonElement(RuleFixtures.rule).jsonObject) as Refinement.Refined).value
    private val action = directCallsAction(rule.constraint as RuleConstraint.NoDirectCalls)
    private val old = arrayOf(call("save(\"1\")", ONCE), call("save(\"2\")", TWICE), call("save(\"3\")", TWICE))

    @Test
    fun `a baseline that lists each call proves that no other call exists`() {
        val report = check(page(*old), ONCE, TWICE)

        assertEquals(RuleResult.PROVEN_ABSENT, report.result)
        assertEquals(emptyList<SitesSite>(), report.violations)
        assertEquals(RuleBaselineReport(entries = 2, acceptedCalls = 3, differences = emptyList()), report.baseline)
    }

    @Test
    fun `a call in a declaration without an entry is the only violation`() {
        val report = check(page(*old, call("save(\"4\")", NEW)), ONCE, TWICE, NEW)

        assertEquals(RuleResult.VIOLATED, report.result)
        assertEquals(listOf(5), report.violations.map { it.line })
        assertEquals(3, report.baseline?.acceptedCalls)
        assertEquals(emptyList<RuleBaselineDifference>(), report.baseline?.differences)
    }

    @Test
    fun `one more call in a listed declaration makes each of its calls a violation`() {
        val report = check(page(*old, call("save(\"4\")", ONCE)), ONCE, TWICE)

        assertEquals(RuleResult.VIOLATED, report.result)
        assertEquals(listOf(2, 5), report.violations.map { it.line })
        assertEquals(
            listOf(ONCE.difference(RuleBaselineState.EXCEEDED, calls = 1, found = 2)),
            report.baseline?.differences,
        )
        assertEquals(2, report.baseline?.acceptedCalls)
    }

    @Test
    fun `an entry with fewer calls than it says is stale and violates the rule`() {
        for ((rows, found) in listOf(old.take(2) to 1, old.take(1) to 0)) {
            val callers = if (found == 0) arrayOf(ONCE) else arrayOf(ONCE, TWICE)
            val report = check(page(*rows.toTypedArray()), *callers)

            assertEquals(RuleResult.VIOLATED, report.result)
            assertEquals(emptyList<SitesSite>(), report.violations)
            assertEquals(
                listOf(TWICE.difference(RuleBaselineState.STALE, calls = 2, found = found)),
                report.baseline?.differences,
            )
            assertEquals(12, presentRuleCheck(Refinement.Refined(report)).exit.code)
        }
    }

    @Test
    fun `an entry is not stale when a call can be missing`() {
        val unclassified = reference("save(\"3\")", MENTION, TWICE)
        for (reply in
            listOf(
                SitesReplyFixtures.partialAnswer(old[0], old[1]),
                page(old[0], old[1], unclassified),
            )) {
            val report = check(reply, ONCE, TWICE)
            assertEquals(RuleResult.NOT_PROVEN, report.result)
            assertEquals(
                listOf(TWICE.difference(RuleBaselineState.NOT_CONFIRMED, calls = 2, found = 1)),
                report.baseline?.differences,
            )
        }
    }

    @Test
    fun `a new call violates the rule on a partial read`() {
        val report = check(SitesReplyFixtures.partialAnswer(call("save(\"4\")", NEW)), NEW)
        assertEquals(RuleResult.VIOLATED, report.result)
        assertEquals(CompletenessState.PARTIAL, report.completeness.state)
    }

    @Test
    fun `an entry covers the declaration in any file`() {
        val moved = arrayOf(call("save(\"1\")", ONCE, MOVED), old[1], old[2])
        assertEquals(RuleResult.PROVEN_ABSENT, check(page(*moved), ONCE, TWICE).result)
    }

    @Test
    fun `a call in a local function counts for the declaration around it`() {
        val local =
            reference("save(\"1\")", CALL)
                .heldBy(
                    RelationReferenceOwnershipDocument.LocalDeclarationOwned(
                        SitesReplyFixtures.declaration("exact:v5:local", "local"),
                        SitesReplyFixtures.declaration(ONCE.reference, "once"),
                    )
                )
        assertEquals(RuleResult.PROVEN_ABSENT, check(page(local, old[1], old[2]), ONCE, TWICE).result)
    }

    @Test
    fun `a check without a baseline reads no key and has no baseline field`() {
        val tool = ScriptedSites(action to page(*old))
        val report = (RuleChecker(tool, files).check(rule, RuleCheckBaseline.None) as Refinement.Refined).value

        tool.assertConsumed()
        assertEquals(3, report.violations.size)
        assertTrue("baseline" !in presentRuleCheck(Refinement.Refined(report)).text)
    }

    @Test
    fun `a caller that the query for keys leaves out stops the check`() {
        val tool =
            ScriptedSites(
                action to page(*old),
                callerKeysAction(listOf(ONCE.reference, TWICE.reference)) to SitesReplyFixtures.keys(ONCE.row()),
            )
        val stop = (RuleChecker(tool, files).check(rule, baseline()) as Refinement.Rejected).failure
        assertEquals(SitesStop.Refused(SitesRefusalReason.CALLER_KEY_MISSING), stop)
    }

    @Test
    fun `the first baseline counts the calls of each caller and accepts the same source`() {
        val written = present(page(*old), ONCE, TWICE)

        assertEquals(0, written.exit.code)
        assertEquals(Json.parseToJsonElement(RuleFixtures.baseline), Json.parseToJsonElement(written.text))
        assertEquals("", diagnostics.toString())
    }

    @Test
    fun `a rule without a call has a baseline without entries`() {
        val written = present(page(reference("import", MENTION, context = RelationReferenceContextDocument.IMPORT)))
        val document = Json.decodeFromString(RuleBaselineDocument.serializer(), written.text)
        assertEquals(emptyList<RuleBaselineEntryDocument>(), document.entries)
    }

    @Test
    fun `a baseline is refused when a check with it could not pass`() {
        val value = RelationReferenceUsageDocument.FUNCTION_VALUE
        val cases =
            listOf(
                SitesReplyFixtures.partialAnswer(old[0]) to "PARTIAL_READ",
                page(
                    old[0],
                    reference("::save", value, context = RelationReferenceContextDocument.CALLABLE_REFERENCE),
                ) to "FUNCTION_VALUES",
                page(old[0], reference("save(\"2\")", MENTION, TWICE)) to "UNCLASSIFIED_OCCURRENCES",
            )
        for ((reply, reason) in cases) {
            val refused = present(reply)
            assertEquals(10, refused.exit.code, reason)
            assertTrue("\"reasons\":[\"$reason\"]" in refused.text, refused.text)
            assertTrue(reason in diagnostics, diagnostics.toString())
        }
    }

    @Test
    fun `a baseline has no file that the check could not read`() {
        val document = Json.decodeFromString(RuleBaselineDocument.serializer(), RuleFixtures.baseline)
        fun sized(entries: Int) =
            document.copy(entries = List(entries) { RuleBaselineEntryDocument("f".repeat(1_000) + it, calls = 1) })

        assertEquals(emptyList<RuleBaselineRefusalReason>(), sized(entries = 900).sizeReasons())
        assertEquals(listOf(RuleBaselineRefusalReason.FILE_TOO_LARGE), sized(entries = 1_100).sizeReasons())
    }

    @Test
    fun `a baseline is refused when a caller has no declaration key`() {
        val refusal =
            ((checker(keysWithout(NEW, OUTSIDE_SCOPE), call("save(\"4\")", NEW), reference("save(\"2\")", CALL))
                        .baseline(rule) as Refinement.Refined)
                    .value as RuleBaselineOutcome.Refused)
                .refusal

        assertEquals(listOf(RuleBaselineRefusalReason.UNNAMED_CALLERS), refusal.reasons)
        assertEquals(
            listOf(5 to RuleCallerAbsence.NOT_AUTHORED_SOURCE, 3 to RuleCallerAbsence.NO_DECLARATION),
            refusal.unnamedCalls.map { it.site.line to it.reason },
        )
    }

    @Test
    fun `a call in a generated source is a violation and leaves the entries of a baseline as they are`() {
        val checked = checker(keysWithout(NEW, OUTSIDE_SCOPE), call("save(\"4\")", NEW)).check(rule, baseline())
        val report = (checked as Refinement.Refined).value

        assertEquals(listOf(5), report.violations.map { it.line })
        assertEquals(RuleBaselineReport(entries = 2, acceptedCalls = 3, differences = emptyList()), report.baseline)
    }

    @Test
    fun `an entry is not stale when a call has no caller that a key can name`() {
        val unnamed = reference("save(\"3\")", CALL)
        val report = check(page(old[0], old[1], unnamed), ONCE, TWICE)

        assertEquals(RuleResult.VIOLATED, report.result)
        assertEquals(listOf(4), report.violations.map { it.line })
        assertEquals(
            listOf(TWICE.difference(RuleBaselineState.NOT_CONFIRMED, calls = 2, found = 1)),
            report.baseline?.differences,
        )
    }

    @Test
    fun `a query for keys that stops for another reason stops the check`() {
        val stale = QueryExactFailureDocument.STALE_LOCATION
        for (answer in listOf(keysWithout(NEW, stale), keysWithout(NEW, OUTSIDE_SCOPE, stale))) {
            val stop = checker(answer, call("save(\"4\")", NEW)).check(rule, baseline()) as Refinement.Rejected
            assertEquals(SitesStop.Refused(SitesRefusalReason.CALLER_KEYS_PARTIAL), stop.failure)
        }
    }

    @Test
    fun `the query for keys is a query that the public contract admits`() {
        val argv = listOf("query", "--ref", "exact:v5:A", "--ref", "exact:v5:B", "--fields", "key", "--retain")
        val partial = listOf("--accepted-completeness", "partial")
        val budget = listOf("--max-returned-bytes", "16000000", "--max-results", "1000")
        val lexed = (lexPublicCliArguments(argv + partial + budget) as Refinement.Refined).value
        assertEquals(
            lowerFlags(PublicCliCommandId.QUERY, lexed),
            Refinement.Refined(
                flagJson.encodeToJsonElement(
                    CliEnvelope.serializer(),
                    CliEnvelope(callerKeysAction(listOf("exact:v5:A", "exact:v5:B"))),
                )
            ),
        )
    }

    @Test
    fun `the published schemas admit a baseline, a refusal and a report with a baseline`() {
        val written = present(page(*old), ONCE, TWICE)
        val refused = present(SitesReplyFixtures.partialAnswer(old[0]))
        val report = presentRuleCheck(Refinement.Refined(check(page(old[0]), ONCE)))
        for ((command, text) in
            listOf("rule.baseline" to written.text, "rule.baseline" to refused.text, "rule.check" to report.text)) {
            val described = preparePublicCli(listOf("describe", command, "--section", "output"), none, Path.of("/"))
            val schema = Json.parseToJsonElement(described.text).jsonObject.getValue("content")
            val validator = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema("$schema")
            assertEquals(emptyList<Any>(), validator.validate(text, InputFormat.JSON).toList())
        }
    }

    private val diagnostics = StringBuilder()

    private fun baseline(): RuleCheckBaseline =
        RuleCheckBaseline.Accepted(
            (RuleBaseline.admit(Json.parseToJsonElement(RuleFixtures.baseline).jsonObject, rule) as Refinement.Refined)
                .value
        )

    /** The check of [reply] with the committed baseline, where [callers] are the declarations that hold its calls. */
    private fun check(reply: ToolRpcReply, vararg callers: Caller): RuleCheckReport {
        val tool = ScriptedSites(action to reply, *keyReads(callers))
        val checked = RuleChecker(tool, files).check(rule, baseline())
        tool.assertConsumed()
        return (checked as Refinement.Refined).value
    }

    private fun present(reply: ToolRpcReply, vararg callers: Caller): PublicPreparedOutput {
        diagnostics.clear()
        val tool = ScriptedSites(action to reply, *keyReads(callers))
        val outcome = RuleChecker(tool, files).baseline(rule)
        tool.assertConsumed()
        return presentRuleBaseline(outcome) { diagnostics.append(it) }
    }

    /** A checker that finds the [old] calls and [calls], where [keys] answers for their callers. */
    private fun checker(keys: ToolRpcReply, vararg calls: QueryResultItemDocument): RuleChecker {
        val callers = callerKeysAction(listOf(ONCE, TWICE, NEW).map { it.reference })
        return RuleChecker(ScriptedSites(action to page(*old, *calls), callers to keys), files)
    }

    /** The keys of the listed callers, where Kast refuses the reference of [caller] once for each reason. */
    private fun keysWithout(caller: Caller, vararg reasons: QueryExactFailureDocument): ToolRpcReply =
        SitesReplyFixtures.keys(
            ONCE.row(),
            TWICE.row(),
            failures = reasons.map { SitesReplyFixtures.refusal(caller.reference, it) },
        )

    private fun keyReads(callers: Array<out Caller>): Array<Pair<CliAction, ToolRpcReply>> =
        if (callers.isEmpty()) emptyArray()
        else {
            val rows = callers.map { it.row() }.toTypedArray()
            arrayOf(callerKeysAction(callers.map { it.reference }) to SitesReplyFixtures.keys(*rows))
        }

    private fun page(vararg rows: QueryResultItemDocument) = SitesReplyFixtures.page(*rows)

    private fun call(text: String, caller: Caller, file: String = FILE) =
        reference(text = text, usage = CALL, caller = caller, file = file)

    private fun reference(
        text: String,
        usage: RelationReferenceUsageDocument,
        caller: Caller? = null,
        context: RelationReferenceContextDocument = RelationReferenceContextDocument.CODE,
        file: String = FILE,
    ) =
        SitesReplyFixtures.reference(file = file, start = SOURCE.indexOf(text), context = context, usage = usage)
            .heldBy(owned(caller))

    private fun owned(caller: Caller?): RelationReferenceOwnershipDocument =
        if (caller == null) RelationReferenceOwnershipDocument.FileScoped(RelationReferenceContextDocument.IMPORT)
        else
            RelationReferenceOwnershipDocument.DeclarationOwned(
                SitesReplyFixtures.declaration(caller.reference, caller.name)
            )

    private val files = SitesFiles { name -> SOURCE.toByteArray().takeIf { name == FILE || name == MOVED } }
    private val none: InputStream = InputStream.nullInputStream()
}

/** A declaration that calls the target. */
private data class Caller(val name: String) {
    val reference = "exact:v5:$name"

    fun difference(state: RuleBaselineState, calls: Int, found: Int) =
        RuleBaselineDifference(
            declarationKey = "v1:function:app.$name:()",
            state = state,
            calls = calls,
            found = found,
        )

    fun row(): Pair<String, QuerySymbolKeyDocument> =
        reference to
            QuerySymbolKeyDocument.Available(
                (DeclarationKeyDocument.parse("v1:function:app.$name:()") as Refinement.Refined).value
            )
}

private val ONCE = Caller("once")
private val TWICE = Caller("twice")
private val NEW = Caller("new")
private val CALL = RelationReferenceUsageDocument.CALL
private val OUTSIDE_SCOPE = QueryExactFailureDocument.OUTSIDE_SCOPE
private val MENTION = RelationReferenceUsageDocument.MENTION

private const val FILE = "app/src/main/kotlin/Use.kt"
private const val MOVED = "app/src/main/kotlin/moved/Use.kt"

private val SOURCE =
    """
    import shop.save
    fun once() = save("1")
    fun twice() { save("2")
      save("3") }
    fun new() = save("4")
    fun reference() = use(::save)
    """
        .trimIndent()

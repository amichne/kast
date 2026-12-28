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
import java.time.LocalDate
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals

/** Calls of one forbidden function in one source file, and the check that reads them. */
internal open class RuleBaselineCase {
    internal val rule =
        (admitRuleFile(Json.parseToJsonElement(RuleFixtures.rule).jsonObject) as Refinement.Refined).value
    internal val action = directCallsAction(rule.constraint as RuleConstraint.NoDirectCalls)
    internal val old = arrayOf(call("save(\"1\")", ONCE), call("save(\"2\")", TWICE), call("save(\"3\")", TWICE))

    /** [baseline] as a check reads it on [today]. */
    internal fun accepted(baseline: String = RuleFixtures.baseline, today: LocalDate = TODAY): RuleCheckBaseline =
        RuleCheckBaseline.Accepted(
            (RuleBaseline.admit(Json.parseToJsonElement(baseline).jsonObject, rule) as Refinement.Refined).value,
            today,
        )

    /** The check of [reply] with the committed baseline, where [callers] are the declarations that hold its calls. */
    internal fun check(reply: ToolRpcReply, vararg callers: RuleCallerFixture): RuleCheckReport =
        check(accepted(), reply, *callers)

    internal fun check(
        baseline: RuleCheckBaseline,
        reply: ToolRpcReply,
        vararg callers: RuleCallerFixture,
    ): RuleCheckReport {
        val tool = ScriptedSites(action to reply, *keyReads(callers))
        val checked = RuleChecker(tool, files).check(rule, baseline)
        tool.assertConsumed()
        return (checked as Refinement.Refined).value
    }

    internal fun keyReads(callers: Array<out RuleCallerFixture>): Array<Pair<CliAction, ToolRpcReply>> =
        if (callers.isEmpty()) emptyArray()
        else {
            val rows = callers.map { it.row() }.toTypedArray()
            arrayOf(callerKeysAction(callers.map { it.reference }) to SitesReplyFixtures.keys(*rows))
        }

    internal fun page(vararg rows: QueryResultItemDocument) = SitesReplyFixtures.page(*rows)

    internal fun call(text: String, caller: RuleCallerFixture, file: String = FILE) =
        reference(text = text, usage = CALL, caller = caller, file = file)

    internal fun reference(
        text: String,
        usage: RelationReferenceUsageDocument,
        caller: RuleCallerFixture? = null,
        context: RelationReferenceContextDocument = RelationReferenceContextDocument.CODE,
        file: String = FILE,
    ) =
        SitesReplyFixtures.reference(file = file, start = SOURCE.indexOf(text), context = context, usage = usage)
            .heldBy(owned(caller))

    internal fun owned(caller: RuleCallerFixture?): RelationReferenceOwnershipDocument =
        if (caller == null) RelationReferenceOwnershipDocument.FileScoped(RelationReferenceContextDocument.IMPORT)
        else
            RelationReferenceOwnershipDocument.DeclarationOwned(
                SitesReplyFixtures.declaration(caller.reference, caller.name)
            )

    /** Kast prints a schema for the output of [command], and [text] satisfies it. */
    internal fun assertPublished(command: String, text: String) {
        val argv = listOf("describe", command, "--section", "output")
        val described = preparePublicCli(argv, InputStream.nullInputStream(), Path.of("/"))
        val schema = Json.parseToJsonElement(described.text).jsonObject.getValue("content")
        val validator = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema("$schema")
        assertEquals(emptyList<Any>(), validator.validate(text, InputFormat.JSON).toList())
    }

    internal val files = SitesFiles { name -> SOURCE.toByteArray().takeIf { name == FILE || name == MOVED } }

    internal companion object {
        val ONCE = RuleCallerFixture("once")
        val TWICE = RuleCallerFixture("twice")
        val NEW = RuleCallerFixture("new")
        val CALL = RelationReferenceUsageDocument.CALL
        val OUTSIDE_SCOPE = QueryExactFailureDocument.OUTSIDE_SCOPE
        val MENTION = RelationReferenceUsageDocument.MENTION
        const val MOVED = "app/src/main/kotlin/moved/Use.kt"
        val TODAY: LocalDate = LocalDate.of(2026, 12, 28)

        /** The last day of the waiver in `waived.json`. */
        val LAST_DAY: LocalDate = LocalDate.of(2027, 3, 31)
    }
}

/** A declaration that calls the target. */
internal data class RuleCallerFixture(val name: String) {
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

private const val FILE = "app/src/main/kotlin/Use.kt"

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

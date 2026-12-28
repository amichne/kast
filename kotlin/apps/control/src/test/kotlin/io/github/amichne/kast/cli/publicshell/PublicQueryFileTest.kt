package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.QueryCostPlanReply
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QuerySetOperandDocument
import io.github.amichne.kast.protocol.contract.setOperand
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class PublicQueryFileTest {
    private val file = fixture("callers-outside-tests")
    private val key = "v1:function:shop.orders.refund:(shop.orders.Order)"
    private val target = arrayOf("--bind", "target=$key")
    private val tests = arrayOf("--bind", "tests=src/test")
    private val helpers = arrayOf("--bind=helpers=shop.testing")

    @Test
    fun `one file runs with the values that the caller binds`(@TempDir directory: Path) {
        val planned = plan(directory, file, *target, *tests, *helpers)
        assertEquals(PublicShellExit.COMPLETE, planned.output.exit, planned.diagnostics.toString())
        val reply = Json.decodeFromString(QueryCostPlanReply.serializer(), planned.output.text)
        check(reply is QueryCostPlanReply.Planned) { "Unexpected reply $reply" }

        val source = reply.request.from
        check(source is QueryFromDocument.DeclarationKey) { "Unexpected source $source" }
        assertEquals(key, source.key.value)
        val scopes = reply.request.steps.values.mapNotNull { it.setOperand() }.map(::scopeOf)
        assertEquals("src/test", scopes.first().directory?.path?.value)
        assertEquals("shop.testing", scopes.last().packageName?.name?.value)
    }

    @Test
    fun `each parameter has one declaration, one value and a field of its type`(@TempDir directory: Path) {
        val cases =
            mapOf(
                rejected(directory, file, *target, *tests) to "PARAMETER_UNBOUND. helpers",
                rejected(directory, file, *target, *tests, *helpers, "--bind", "other=x") to "PARAMETER_UNKNOWN.",
                rejected(directory, changed("\"tests\":", "\"extra\":"), *target, *helpers, "--bind", "extra=x") to
                    "PARAMETER_UNDECLARED. The request uses tests",
                rejected(
                    directory,
                    changed("\"package_name\": { \"parameter\": \"helpers\" }", "\"package_name\": \"x\""),
                    *target,
                    *tests,
                    *helpers,
                ) to "PARAMETER_UNUSED. The request does not use helpers",
                rejected(directory, changed("\"PACKAGE\" }", "\"DIRECTORY\" }"), *target, *tests, *helpers) to
                    "PARAMETER_WRONG_FIELD. The request uses helpers",
                rejected(
                    directory,
                    changed("\"FUNCTION\"]", "\"FUNCTION\", { \"parameter\": \"tests\" }]"),
                    *target,
                    *tests,
                    *helpers,
                ) to "PARAMETER_WRONG_FIELD. The request uses tests",
            )
        for ((diagnostic, expected) in cases) assertTrue(expected in diagnostic, "$expected: $diagnostic")
    }

    @Test
    fun `an unknown field or type makes the file malformed`(@TempDir directory: Path) {
        for (malformed in
            listOf(
                changed("\"parameters\":", "\"note\": \"x\", \"parameters\":"),
                changed("\"PACKAGE\" }", "\"MODULE\" }"),
                changed("\"PACKAGE\" }", "\"PACKAGE\", \"default\": \"x\" }"),
                changed("\"parameter\": \"helpers\"", "\"parameter\": \"two words\""),
                changed("\"parameter\": \"helpers\"", "\"parameter\": \"helpers\", \"note\": \"x\""),
            )) {
            assertTrue("MALFORMED_QUERY_FILE" in rejected(directory, malformed, *target, *tests, *helpers), malformed)
        }
    }

    @Test
    fun `a query file is one run that holds no value of a Host`(@TempDir directory: Path) {
        for (name in listOf("source-result", "source-refs", "right-result", "concat-result", "nested-result")) {
            val diagnostic = rejected(directory, fixture("issued/$name"))
            assertTrue("QUERY_FILE_HOLDS_ISSUED_REFERENCE" in diagnostic, "$name: $diagnostic")
        }
        assertTrue("QUERY_FILE_RUN_REQUIRED" in rejected(directory, fixture("read-result")))
    }

    @Test
    fun `a query file starts at no file offset, and a plain run can`(@TempDir directory: Path) {
        for (name in listOf("source-location", "nested-location")) {
            val diagnostic = rejected(directory, fixture("offset/$name"))
            assertTrue("QUERY_FILE_HOLDS_FILE_OFFSET" in diagnostic, "$name: $diagnostic")
        }
        assertEquals(PublicShellExit.COMPLETE, plan(directory, fixture("offset/run")).output.exit)
    }

    @Test
    fun `bindings need a query file`(@TempDir directory: Path) {
        val run = fixture("run")
        assertEquals(PublicShellExit.COMPLETE, plan(directory, run).output.exit)
        assertTrue("BINDING_WITHOUT_QUERY_FILE" in rejected(directory, run, *tests))

        fun failure(vararg flags: String) =
            when (val parsed = parsePublicCliArguments(listOf("query") + flags)) {
                is Refinement.Refined -> error("Admitted ${flags.toList()}")
                is Refinement.Rejected -> parsed.failure
            }
        val flag = PublicCliFlag.BIND
        assertEquals(
            PublicCliArgumentFailure.Conflict(flag, PublicCliCombination.BIND_WITH_REQUEST),
            failure("--all", *tests),
        )
        assertEquals(
            PublicCliArgumentFailure.Conflict(flag, PublicCliCombination.BIND_ONCE_PER_PARAMETER),
            failure("--request", "file.json", *tests, *tests),
        )
        for (malformed in listOf("tests", "tests=", "=src/test", "1tests=src/test")) {
            assertEquals(
                PublicCliArgumentFailure.Flag(flag, PublicCliFlagProblem.INVALID_VALUE),
                failure("--request", "file.json", "--bind", malformed),
            )
        }
    }

    private fun scopeOf(operand: QuerySetOperandDocument) =
        when (operand) {
            is QueryFromDocument.Result -> error("Unexpected retained input $operand")
            is QuerySetOperandDocument.Query -> {
                val source = operand.query.from
                check(source is QueryFromDocument.Symbols) { "Unexpected source $source" }
                source.scope
            }
        }

    private data class Planned(val output: PublicPreparedOutput, val diagnostics: List<String>)

    private fun plan(directory: Path, content: String, vararg flags: String): Planned {
        Files.writeString(directory.resolve("query.json"), content)
        val diagnostics = mutableListOf<String>()
        val output =
            preparePublicCli(
                argv = listOf("query", "plan", "--request", "query.json") + flags,
                input = "".byteInputStream(),
                directory = directory,
                diagnostic = diagnostics::add,
            )
        return Planned(output, diagnostics)
    }

    private fun rejected(directory: Path, content: String, vararg flags: String): String {
        val planned = plan(directory, content, *flags)
        assertEquals(PublicShellExit.INPUT, planned.output.exit, planned.output.text)
        return planned.diagnostics.single()
    }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResourceAsStream("/query-file/$name.json")) { "No fixture $name" }
            .use { it.readBytes().decodeToString() }

    private fun changed(old: String, new: String): String = file.replaceOnce(old, new)

    private fun String.replaceOnce(old: String, new: String): String {
        check(old in this) { "The fixture has no $old" }
        return replaceFirst(old, new)
    }
}

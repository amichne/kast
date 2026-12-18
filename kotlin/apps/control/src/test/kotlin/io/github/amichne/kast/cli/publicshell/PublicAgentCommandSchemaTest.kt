package io.github.amichne.kast.cli.publicshell

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** `kast describe COMMAND` publishes the JSON contract of each agent command, and the reports Kast encodes meet it. */
class PublicAgentCommandSchemaTest {
    private fun described(vararg argv: String): PublicPreparedOutput {
        val parsed = parsePublicCliArguments(listOf("describe", *argv))
        val command = assertInstanceOf<PublicCliCommand.DescribeAgent>((parsed as Refinement.Refined).value)
        return describeAgentCommand(command)
    }

    private fun validator(command: PublicAgentCommand) =
        SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
            .getSchema(agentCommandSchema(command).toString())

    private fun errors(command: PublicAgentCommand, document: String) =
        validator(command).validate(document, InputFormat.JSON)

    private inline fun <reified T> assertInstanceOf(value: Any): T {
        assertTrue(value is T, "$value")
        return value as T
    }

    @Test
    fun `describe prints the output schema of each agent command with or without the section`() {
        for (command in PublicAgentCommand.entries) {
            val plain = described(command.id)
            assertEquals(PublicShellExit.COMPLETE, plain.exit)
            assertEquals(plain, described(command.id, "--section", "output"))
            val document = Json.parseToJsonElement(plain.text).jsonObject
            assertEquals(command.id, document.getValue("command").jsonPrimitive.content)
            val content = document.getValue("content").jsonObject
            assertEquals("#/\$defs/${command.definition}", content.getValue("\$ref").jsonPrimitive.content)
            assertTrue(content.getValue("\$defs").jsonObject.containsKey(command.definition), command.id)
        }
    }

    @Test
    fun `an agent command has no input or examples section and no schema browsing`() {
        for (argv in listOf(listOf("find", "--section", "input"), listOf("find", "--section", "examples"))) {
            assertEquals(
                Refinement.Rejected(PublicCliArgumentFailure.INVALID_VALUE),
                parsePublicCliArguments(listOf("describe") + argv),
            )
        }
        assertEquals(
            Refinement.Rejected(PublicCliArgumentFailure.INVALID_SCHEMA_SELECTION),
            parsePublicCliArguments(listOf("describe", "callers", "--section", "output", "--pointer", "")),
        )
    }

    @Test
    fun `each report that Kast encodes meets its command's schema`() {
        val reports =
            listOf(
                PublicAgentCommand.CALLERS to "callers/complete.expected.json",
                PublicAgentCommand.CALLERS to "callers/unproven.expected.json",
                PublicAgentCommand.CALLERS to "callers/qualified-omission.expected.json",
                PublicAgentCommand.IMPACT to "impact/traced.expected.json",
                PublicAgentCommand.IMPACT to "impact/traced-unproven-listing.expected.json",
                PublicAgentCommand.IMPACT to "impact/partial.expected.json",
                PublicAgentCommand.IMPACT to "impact/unproven.expected.json",
                PublicAgentCommand.IMPACT to "impact/unseeded.expected.json",
                PublicAgentCommand.AFFECTED to "affected/one-change.expected.json",
                PublicAgentCommand.AFFECTED to "affected/rename.expected.json",
            )
        for ((command, name) in reports) {
            assertEquals(emptyList<Any>(), errors(command, resource(name)).map { it.toString() }, name)
        }
    }

    @Test
    fun `a report with a complete boolean or a reply type does not meet the schema`() {
        val complete = """{"state":"complete","gaps":[]}"""
        val rejected =
            listOf(
                PublicAgentCommand.CALLERS to
                    """{"type":"complete","callers":[],"result":"r","proof_model":{},"callable_reference_sites":[]}""",
                PublicAgentCommand.FIND to
                    """{"name":"a","complete":true,"locals":"exclude","declarations":[],"text_only_total":0,""" +
                        """"text_only":{}}""",
                PublicAgentCommand.FIND to
                    """{"name":"a","completeness":$complete,"complete":true,"locals":"exclude","declarations":[],""" +
                        """"text_only_total":0,"text_only":{}}""",
                // A partial answer names at least one gap, and a complete one names none.
                PublicAgentCommand.CHECK to
                    """{"completeness":{"state":"partial","gaps":[]},"diagnostics":[],"coverage":null}""",
                PublicAgentCommand.CHECK to
                    """{"completeness":{"state":"complete","gaps":["NOT_EXHAUSTIVE"]},"diagnostics":[],"coverage":null}""",
            )
        for ((command, document) in rejected) {
            assertFalse(errors(command, document).isEmpty(), document)
        }
        assertTrue(errors(PublicAgentCommand.CHECK, """{"completeness":$complete,"diagnostics":[],"coverage":null}""").isEmpty())
    }

    private fun resource(name: String) = checkNotNull(javaClass.getResource("/$name")).readText()
}

package io.github.amichne.kast.cli.publicshell

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CompletenessGap
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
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
            .getSchema(Json.encodeToString(AgentCommandsSchemaDocument.serializer(), agentCommandSchema(command)))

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
                PublicCliFlag.SECTION.invalidValue(),
                parsePublicCliArguments(listOf("describe") + argv),
            )
        }
        assertEquals(
            Refinement.Rejected(PublicCliInvocationFailure.INVALID_SCHEMA_SELECTION),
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
        val complete = OldCompleteness("COMPLETE", emptyList())
        val find =
            OldFind("a", locals = "EXCLUDE", declarations = emptyList(), textOnlyTotal = 0, textOnly = emptyMap())
        val rejected =
            listOf(
                PublicAgentCommand.CALLERS to
                    oldJson.encodeToString(OldCallers.serializer(), OldCallers("complete", emptyList(), "r")),
                PublicAgentCommand.FIND to oldJson.encodeToString(OldFind.serializer(), find.copy(complete = true)),
                PublicAgentCommand.FIND to
                    oldJson.encodeToString(OldFind.serializer(), find.copy(completeness = complete, complete = true)),
                // A partial answer names at least one gap, and a complete one names none.
                PublicAgentCommand.CHECK to
                    oldJson.encodeToString(OldCheck.serializer(), OldCheck(OldCompleteness("PARTIAL", emptyList()))),
                PublicAgentCommand.CHECK to
                    oldJson.encodeToString(
                        OldCheck.serializer(),
                        OldCheck(OldCompleteness("COMPLETE", listOf("NOT_EXHAUSTIVE"))),
                    ),
            )
        for ((command, document) in rejected) {
            assertFalse(errors(command, document).isEmpty(), document)
        }
        val accepted = oldJson.encodeToString(OldCheck.serializer(), OldCheck(complete))
        assertTrue(errors(PublicAgentCommand.CHECK, accepted).isEmpty(), accepted)
    }

    @Test
    fun `the published gaps are the gaps of every answer, in their one order`() {
        val schema = Json.parseToJsonElement(resource("agent-commands.schema.json")).jsonObject
        val published = schema.getValue("\$defs").jsonObject.getValue("Gap").jsonObject.getValue("enum").jsonArray

        assertEquals(CompletenessGap.entries.map { it.name }, published.map { it.jsonPrimitive.content })
    }

    private fun resource(name: String) = checkNotNull(javaClass.getResource("/$name")).readText()
}

/** Writes each test document as it is declared, with its nulls, so a required member is present when null. */
private val oldJson = Json { encodeDefaults = true }

@Serializable private data class OldCompleteness(val state: String, val gaps: List<String>)

/** The callers report as it was before 1.0: a reply type in place of a completeness object. */
@Serializable
private data class OldCallers(
    val type: String,
    val callers: List<String>,
    val result: String,
    @SerialName("proof_model") val proofModel: Map<String, String> = emptyMap(),
    @SerialName("callable_reference_sites") val callableReferenceSites: List<String> = emptyList(),
)

/** A find answer that can carry the removed complete boolean beside, or in place of, its completeness. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
private data class OldFind(
    val name: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val completeness: OldCompleteness? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val complete: Boolean? = null,
    val locals: String,
    val declarations: List<String>,
    @SerialName("text_only_total") val textOnlyTotal: Int,
    @SerialName("text_only") val textOnly: Map<String, Int>,
)

@Serializable
private data class OldCheck(
    val completeness: OldCompleteness,
    val diagnostics: List<String> = emptyList(),
    val coverage: String? = null,
)

package io.github.amichne.kast.cli.publicshell

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.cli.CliBoundaryExitStatus
import io.github.amichne.kast.cli.boundaryExit
import io.github.amichne.kast.cli.direct.managedPreparationRejected
import io.github.amichne.kast.cli.direct.managedWorkspaceRejected
import io.github.amichne.kast.cli.effects.DeclaredEffectSetSchemas
import io.github.amichne.kast.cli.rpc.QueryDeliveryFixtures
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.cli.rpc.presentToolRpcExit
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.distribution.contract.ContainerFailure
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallReplacementRecipeDocument
import io.github.amichne.kast.protocol.registry.PUBLIC_TOOL_CONTRACT_VERSION
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class PublicCliDiscoveryTest {
    @Test
    fun `query schema JSON gives each property its own indented line`() {
        val schema =
            describePublicCli(
                PublicCliCommand.Describe(
                    PublicCliCommandId.QUERY,
                    PublicCliDescribeSection.INPUT,
                )
            )
        val encoded = encodePublicCliDescriptor(schema)
        assertTrue(encoded.startsWith("{\n  \""))
        assertTrue(encoded.lineSequence().any { it.trimStart().startsWith("\"properties\": {") })
        assertEquals(
            PublicToolContract.parameters(PublicToolIdentity.QUERY_SYMBOLS),
            Json.parseToJsonElement(encoded).jsonObject.getValue("content"),
        )
    }

    @Test
    fun `operation boundaries are available before schema browsing or semantic effects`() {
        val inventory = document(null, PublicCliDescribeSection.INVENTORY)
        val query =
            inventory
                .getValue("content")
                .jsonArray
                .map { it.jsonObject }
                .single { it.getValue("command").jsonPrimitive.content == "query" }
        val description = query.getValue("description").jsonPrimitive.content
        for (choice in listOf("SELECT:", "RELATION/TRAVERSAL:", "TRACE:", "IMPACT:")) {
            assertTrue(description.contains(choice), choice)
            assertTrue(publicCliHelp(PublicCliCommandId.QUERY).contains(choice), choice)
        }
        assertTrue(description.contains("whole invocation range"))
        assertTrue(description.contains("no arbitrary depth control"))
        assertTrue(description.contains("not a general declaration dependency walk"))
    }

    @Test
    fun `query and set descriptors advertise projection of unsuccessful semantic answers`() {
        for (command in
            listOf(
                PublicCliCommandId.QUERY,
                PublicCliCommandId.DECLARED_EFFECTS_CHECK,
                PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT,
                PublicCliCommandId.EDIT_RESTORE,
                PublicCliCommandId.INSPECTION_RUN,
                PublicCliCommandId.EDIT_CLEANUP,
            )) {
            val summary = document(command, PublicCliDescribeSection.SUMMARY).getValue("content").jsonObject
            val scope = summary.getValue("projection").jsonObject.getValue("scope").jsonPrimitive.content
            assertTrue(scope.contains("Complete, partial and rejected semantic answers keep their exit status"))
            assertTrue(scope.contains("Command, runtime, I/O and protocol failures pass through unchanged"))
            assertTrue(scope.contains("Unfiltered output_schema"))
        }
    }

    @Test
    fun `inventory has fixed contract fields and the supported commands`() {
        val result = document(null, PublicCliDescribeSection.INVENTORY)
        assertEquals(setOf("schema", "public_contract_version", "section", "content"), result.keys)
        assertEquals("kast.cli.describe.v1", result.getValue("schema").jsonPrimitive.content)
        assertEquals(
            PUBLIC_TOOL_CONTRACT_VERSION.toString(),
            result.getValue("public_contract_version").jsonPrimitive.content,
        )
        assertEquals(
            listOf(
                "query",
                "query.plan",
                "result.read",
                "source.read",
                "diagnostic.check",
                "declared-effects.check",
                "inspection.run",
                "rule.check",
                "rule.baseline",
                "edit.add-declaration",
                "edit.replace-body",
                "edit.plan-call-replacement",
                "edit.restore",
                "edit.cleanup",
                "describe",
            ),
            result.getValue("content").jsonArray.map { it.jsonObject.getValue("command").jsonPrimitive.content },
        )
    }

    @Test
    fun `inventory says what each command is for and where its flags and schemas are`() {
        for (entry in document(null, PublicCliDescribeSection.INVENTORY).getValue("content").jsonArray) {
            val fields = entry.jsonObject
            assertEquals(
                setOf("command", "argv", "effect", "input_modes", "description", "details"),
                fields.keys,
            )
            assertEquals(
                listOf("kast", "describe", fields.getValue("command").jsonPrimitive.content),
                fields.getValue("details").jsonArray.map { it.jsonPrimitive.content },
            )
        }
    }

    @Test
    fun `summary flags share parser inventory`() {
        for (command in PublicCliCommandId.entries) {
            val result = document(command, PublicCliDescribeSection.SUMMARY)
            assertEquals(command.id, result.getValue("command").jsonPrimitive.content)
            val summary = result.getValue("content").jsonObject
            assertEquals(
                flagsFor(command).map { it.spelling },
                summary.getValue("flags").jsonArray.map { it.jsonObject.getValue("name").jsonPrimitive.content },
            )
            if (command == PublicCliCommandId.DESCRIBE)
                assertFalse(
                    summary.getValue("flags").jsonArray.any {
                        it.jsonObject.getValue("name").jsonPrimitive.content == "--workspace"
                    }
                )
        }
    }

    @Test
    fun `query and plan show the optional inline list and set selection schema`() {
        for (command in listOf(PublicCliCommandId.QUERY, PublicCliCommandId.QUERY_PLAN)) {
            val summary = document(command, PublicCliDescribeSection.SUMMARY).getValue("content").jsonObject
            val flags = summary.getValue("flags").jsonArray.map { it.jsonObject }
            val sets = flags.single { it.containsKey("optional_inline_value") }
            assertEquals("--declared-effects", sets.getValue("name").jsonPrimitive.content)
            assertEquals("false", sets.getValue("takes_value").jsonPrimitive.content)
            assertEquals("=ID[,ID...]", sets.getValue("optional_inline_value").jsonPrimitive.content)
            val schema = sets.getValue("schema").toString()
            assertTrue("NAMED" in schema && "ALL" in schema)
            assertTrue("--declared-effects=ID,ID" in publicCliHelp(command))
        }
    }

    @Test
    fun `query and plan show the impact seed schema, the flows and the value paths output`() {
        for (command in listOf(PublicCliCommandId.QUERY, PublicCliCommandId.QUERY_PLAN)) {
            val summary = document(command, PublicCliDescribeSection.SUMMARY).getValue("content").jsonObject
            val flags =
                summary.getValue("flags").jsonArray.associateBy { it.jsonObject.getValue("name").jsonPrimitive.content }
            val seed = flags.getValue("--impact-seed").jsonObject.getValue("schema").jsonObject
            assertEquals(
                setOf("enclosing", "callable", "anchor", "candidate_ref"),
                seed.getValue("properties").jsonObject.keys,
            )
            assertEquals(listOf("kotlin-forward-v1", "kotlin-java-forward-v2"), flags.spellings("--flow"))
            assertTrue("value-paths" in flags.spellings("--output"))
            assertTrue("--impact-seed SEED" in publicCliHelp(command))
        }
    }

    private fun Map<String, JsonElement>.spellings(flag: String) =
        getValue(flag).jsonObject.getValue("value_spellings").jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun `packaged examples admit and misspelled examples reject`() {
        for (command in PublicCliCommandId.entries - PublicCliCommandId.DESCRIBE) {
            val examples = document(command, PublicCliDescribeSection.EXAMPLES).getValue("content").jsonArray
            when (command) {
                PublicCliCommandId.DECLARED_EFFECTS_CHECK ->
                    assertEquals(
                        DeclaredEffectSetSchemas.Published.entries.map {
                            Json.parseToJsonElement(DeclaredEffectSetSchemas.render(it))
                        },
                        examples.map { it.jsonObject.getValue("value") },
                    )
                PublicCliCommandId.EDIT_PLAN_CALL_REPLACEMENT -> {
                    val recipe = examples.single().jsonObject.getValue("value")
                    val decoded = Json.decodeFromJsonElement(CallReplacementRecipeDocument.serializer(), recipe)
                    assertEquals(recipe, Json.encodeToJsonElement(CallReplacementRecipeDocument.serializer(), decoded))
                }
                PublicCliCommandId.RULE_CHECK,
                PublicCliCommandId.RULE_BASELINE -> {
                    val rule = examples.single().jsonObject.getValue("value").jsonObject
                    assertTrue(admitRuleFile(rule) is Refinement.Refined)
                }
                PublicCliCommandId.EDIT_RESTORE,
                PublicCliCommandId.INSPECTION_RUN,
                PublicCliCommandId.EDIT_CLEANUP -> assertTrue(examples.isEmpty(), "$command has flags only")
                PublicCliCommandId.QUERY,
                PublicCliCommandId.QUERY_PLAN,
                PublicCliCommandId.RESULT_READ,
                PublicCliCommandId.SOURCE_READ,
                PublicCliCommandId.DIAGNOSTIC_CHECK,
                PublicCliCommandId.EDIT_ADD_DECLARATION,
                PublicCliCommandId.EDIT_REPLACE_BODY,
                PublicCliCommandId.DESCRIBE ->
                    for (example in examples) assertTrue(
                        PublicToolContract.admit(exampleIdentity(command), example.jsonObject.getValue("value"))
                            is Refinement.Refined,
                        "$command $example",
                    )
            }
        }
        val malformed =
            Json.parseToJsonElement(
                PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS)
                    .examples
                    .getValue("runByName")
                    .value
                    .toString()
                    .replace("\"RUN\"", "\"RNU\"")
            )
        assertTrue(PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, malformed) is Refinement.Rejected)
    }

    @Test
    fun `advertised output schema admits real canonical fixture envelopes and rejects unknown outcomes`() {
        val schema = document(PublicCliCommandId.QUERY, PublicCliDescribeSection.OUTPUT).getValue("content").jsonObject
        val validator =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schema.toString())
        val fixtures = Json.parseToJsonElement(QueryDeliveryFixtures.serialized()).jsonObject
        for ((name, fixture) in fixtures) assertTrue(
            validator.validate(fixture.toString(), InputFormat.JSON).isEmpty(),
            name,
        )
        val valid = fixtures.values.first().toString()
        val type = fixtures.values.first().jsonObject.getValue("type").jsonPrimitive.content
        val malformed = valid.replaceFirst("\"$type\"", "\"unrecognized\"")
        assertFalse(validator.validate(malformed, InputFormat.JSON).isEmpty())
    }

    @Test
    fun `query schema accepts boundary failures and rejects the former reason field`() {
        val schema = document(PublicCliCommandId.QUERY, PublicCliDescribeSection.OUTPUT).getValue("content").jsonObject
        val validator =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schema.toString())
        val failures =
            listOf(
                boundaryExit(CliBoundaryExitStatus.PROTOCOL, "response-decoding-rejected"),
                managedWorkspaceRejected(DaemonOperationFailure.ManagedWorkspace(ContainerFailure.INVALID_GRADLE_HOME)),
                managedPreparationRejected(DaemonOperationFailure.Host(HostFailure.HOST_UNAVAILABLE)),
            )
        for (exit in failures) {
            val reply = presentToolRpcExit(PublicToolIdentity.QUERY_SYMBOLS, exit)
            val encoded = Json.encodeToString<ToolRpcReply>(reply)
            assertTrue(validator.validate(encoded, InputFormat.JSON).isEmpty(), encoded)
            val previous = encoded.replaceFirst("\"failure\"", "\"reason\"")
            assertFalse(validator.validate(previous, InputFormat.JSON).isEmpty(), previous)
        }
    }

    @Test
    fun `plan output resolves every recursive definition and validates all packaged plans`() {
        val summary = document(PublicCliCommandId.QUERY_PLAN, PublicCliDescribeSection.SUMMARY)
        assertEquals(
            "kast.query.plan.v2",
            summary.getValue("content").jsonObject.getValue("output_schema").jsonPrimitive.content,
        )
        val schema =
            document(PublicCliCommandId.QUERY_PLAN, PublicCliDescribeSection.OUTPUT).getValue("content").jsonObject
        val definitions = schema.getValue("\$defs").jsonObject
        assertTrue("impactInvocationReference" in definitions)
        assertTrue("impactExecutionOwner" in definitions)
        fun assertReferences(value: JsonElement) {
            when (value) {
                is JsonObject -> {
                    value["\$ref"]?.jsonPrimitive?.content?.let { reference ->
                        assertTrue(reference.startsWith("#/\$defs/"), reference)
                        assertTrue(reference.removePrefix("#/\$defs/") in definitions, reference)
                    }
                    value.values.forEach(::assertReferences)
                }
                is JsonArray -> value.forEach(::assertReferences)
                else -> Unit
            }
        }
        assertReferences(schema)
        val validator =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schema.toString())
        for ((name, example) in PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS).examples) {
            val admitted = PublicToolContract.admit(PublicToolIdentity.QUERY_SYMBOLS, example.value)
            val plan = preparePlan((admitted as Refinement.Refined).value)
            val violations = validator.validate(plan.text, InputFormat.JSON)
            assertTrue(violations.isEmpty(), "$name: $violations")
        }
    }

    @Test
    fun `query input schema equals the packaged authority`() {
        assertEquals(
            PublicToolContract.parameters(PublicToolIdentity.QUERY_SYMBOLS),
            document(PublicCliCommandId.QUERY, PublicCliDescribeSection.INPUT).getValue("content"),
        )
    }

    @Test
    fun `alias descriptors restrict the action while preserving packaged definitions`() {
        val examples = PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS).examples.values
        val run =
            examples
                .first {
                    it.value.jsonObject.getValue("request").jsonObject.getValue("type").jsonPrimitive.content == "RUN"
                }
                .value
        val read =
            examples
                .first {
                    it.value.jsonObject.getValue("request").jsonObject.getValue("type").jsonPrimitive.content ==
                        "READ_RESULT"
                }
                .value
        val schema = document(PublicCliCommandId.RESULT_READ, PublicCliDescribeSection.INPUT).getValue("content")
        val validator =
            SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12).getSchema(schema.toString())
        assertTrue(validator.validate(read.toString(), InputFormat.JSON).isEmpty())
        assertFalse(validator.validate(run.toString(), InputFormat.JSON).isEmpty())
    }
}

private fun document(
    command: PublicCliCommandId?,
    section: PublicCliDescribeSection,
) =
    Json.parseToJsonElement(encodePublicCliDescriptor(describePublicCli(PublicCliCommand.Describe(command, section))))
        .jsonObject

private fun exampleIdentity(command: PublicCliCommandId): PublicToolIdentity = command.toolIdentity()

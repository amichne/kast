package io.github.amichne.kast.cli.mcp

import com.networknt.schema.InputFormat
import com.networknt.schema.SchemaRegistry
import com.networknt.schema.SpecificationVersion
import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.appserver.query.PublicToolInputFailure
import io.github.amichne.kast.appserver.query.PublicToolParameter
import io.github.amichne.kast.appserver.query.PublicToolRule
import io.github.amichne.kast.protocol.registry.PublicToolCatalog
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive

@Serializable
internal data class McpArgumentEvidence(
    val pointer: String,
    val constraint: McpArgumentConstraint,
    val keyword: McpSchemaKeyword,
    val acceptedValues: List<String> = emptyList(),
    val example: McpArgumentExample,
    /** The owning public rule's correction; absent when the failure is not a public rule violation. */
    val correction: String? = null,
) {
    companion object {
        fun from(
            tool: String,
            failure: PublicToolInputFailure,
            arguments: JsonObject = emptyMcpArguments,
            catalog: PublicToolCatalog = PublicToolCatalog.COMPLETE,
        ): McpArgumentEvidence {
            val parameter =
                when (failure) {
                    is PublicToolInputFailure.Parameter -> failure.parameter
                    is PublicToolInputFailure.Constraint -> failure.firstParameter
                    is PublicToolInputFailure.SourceAnchor -> PublicToolParameter.SOURCE_DECLARATION_NAME
                    PublicToolInputFailure.SchemaMismatch,
                    PublicToolInputFailure.SchemaRejected,
                    PublicToolInputFailure.SyntaxRejected -> null
                }
            val rule =
                when (failure) {
                    is PublicToolInputFailure.Parameter -> failure.rule
                    is PublicToolInputFailure.Constraint -> failure.rule
                    is PublicToolInputFailure.SourceAnchor -> null
                    PublicToolInputFailure.SchemaMismatch,
                    PublicToolInputFailure.SchemaRejected,
                    PublicToolInputFailure.SyntaxRejected -> null
                }
            val schemaEvidence = schemaEvidence(tool, arguments, catalog)
            val pointer = schemaEvidence?.pointer ?: parameter?.path?.split('.')?.joinToString("/", prefix = "/") ?: "/"
            val accepted =
                if (rule == PublicToolRule.RUNNER_CONTROLLED_WORK_LIMIT) listOf("BOUNDED", "RUNNER_CONTROLLED")
                else emptyList()
            val example = if (tool == "query_symbols") McpArgumentExample.querySymbols() else McpArgumentExample()
            return McpArgumentEvidence(
                pointer,
                schemaEvidence?.constraint ?: failure.constraint(rule),
                schemaEvidence?.keyword ?: McpSchemaKeyword.NONE,
                schemaEvidence?.acceptedValues ?: accepted,
                example,
                rule?.correction,
            )
        }

        private fun PublicToolInputFailure.constraint(rule: PublicToolRule?): McpArgumentConstraint =
            when (this) {
                PublicToolInputFailure.SchemaMismatch -> McpArgumentConstraint.SCHEMA_MISMATCH
                PublicToolInputFailure.SchemaRejected -> McpArgumentConstraint.SCHEMA_REJECTED
                PublicToolInputFailure.SyntaxRejected -> McpArgumentConstraint.SYNTAX_REJECTED
                is PublicToolInputFailure.SourceAnchor -> McpArgumentConstraint.SOURCE_ANCHOR_REJECTED
                is PublicToolInputFailure.Parameter,
                is PublicToolInputFailure.Constraint ->
                    McpArgumentConstraint.fromRule(rule ?: error("missing public rule"))
            }

        private fun schemaEvidence(tool: String, arguments: JsonObject, catalog: PublicToolCatalog): SchemaEvidence? {
            val identity = PublicToolIdentity.entries.singleOrNull { it.toolName == tool } ?: return null
            val schema = PublicToolContract.parameters(identity, catalog)
            val violation =
                SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12)
                    .getSchema(schema.toString())
                    .validate(arguments.toString(), InputFormat.JSON)
                    .firstOrNull() ?: return null
            val pointer = violation.instanceLocation.toString().ifEmpty { "/" }
            return SchemaEvidence(
                pointer,
                McpArgumentConstraint.SCHEMA_REJECTED,
                McpSchemaKeyword.from(violation.keyword),
                discriminatorValues(schema, pointer),
            )
        }

        private fun discriminatorValues(schema: JsonObject, pointer: String): List<String> {
            if (pointer == "/request") {
                val action = (schema["\$defs"] as? JsonObject)?.get("Action")
                val values = linkedSetOf<String>()
                (action as? JsonObject)?.get("anyOf")?.jsonArray?.forEach { branch ->
                    val resolved =
                        (branch as? JsonObject)?.get("\$ref")?.jsonPrimitive?.content?.let {
                            resolve(schema, it.removePrefix("#/"))
                        } as? JsonObject
                    (((resolved?.get("properties") as? JsonObject)?.get("type") as? JsonObject)?.get("enum")
                            as? JsonElement)
                        ?.jsonArray
                        ?.map { it.jsonPrimitive.content }
                        ?.let(values::addAll)
                }
                if (values.isNotEmpty()) return values.toList()
            }
            val node = resolve(schema, pointer.removePrefix("/")) as? JsonObject ?: return emptyList()
            val values = linkedSetOf<String>()
            fun visit(candidate: JsonElement) {
                val nodeObject = candidate as? JsonObject ?: return
                nodeObject["\$ref"]?.jsonPrimitive?.content?.let { ref ->
                    resolve(schema, ref.removePrefix("#/"))?.let(::visit)
                }
                for (key in listOf("anyOf", "oneOf", "allOf")) nodeObject[key]?.jsonArray?.forEach(::visit)
                val type = (nodeObject["properties"] as? JsonObject)?.get("type") as? JsonObject
                type?.get("const")?.jsonPrimitive?.content?.let(values::add)
                type?.get("enum")?.jsonArray?.map { it.jsonPrimitive.content }?.let(values::addAll)
            }
            visit(node)
            return values.toList()
        }

        private fun resolve(root: JsonObject, path: String): JsonElement? {
            var current: JsonElement = root
            for (part in path.split('/').filter(String::isNotEmpty)) current =
                (current as? JsonObject)?.get(part.replace("~1", "/").replace("~0", "~")) ?: return null
            return current
        }

        private data class SchemaEvidence(
            val pointer: String,
            val constraint: McpArgumentConstraint,
            val keyword: McpSchemaKeyword,
            val acceptedValues: List<String>,
        )
    }
}

@Serializable
internal enum class McpArgumentConstraint {
    SCHEMA_MISMATCH,
    SCHEMA_REJECTED,
    SYNTAX_REJECTED,
    SOURCE_ANCHOR_REJECTED,
    SIMPLE_NAME,
    INDEXED_WORD,
    WORKSPACE_RELATIVE_PATH,
    PACKAGE_NAME,
    CANONICAL_STEP_LIMIT,
    RUNNER_CONTROLLED_WORK_LIMIT,
    OUTPUT_CONTROL_ALLOWANCE,
    SAME_RETAINED_RESULT,
    DETAIL_TARGET_KIND,
    DETAIL_CURSOR_CONTROL;

    companion object {
        fun fromRule(rule: PublicToolRule): McpArgumentConstraint =
            when (rule) {
                PublicToolRule.SIMPLE_NAME -> SIMPLE_NAME
                PublicToolRule.INDEXED_WORD -> INDEXED_WORD
                PublicToolRule.WORKSPACE_RELATIVE_PATH -> WORKSPACE_RELATIVE_PATH
                PublicToolRule.PACKAGE_NAME -> PACKAGE_NAME
                PublicToolRule.CANONICAL_STEP_LIMIT -> CANONICAL_STEP_LIMIT
                PublicToolRule.RUNNER_CONTROLLED_WORK_LIMIT -> RUNNER_CONTROLLED_WORK_LIMIT
                PublicToolRule.OUTPUT_CONTROL_ALLOWANCE -> OUTPUT_CONTROL_ALLOWANCE
                PublicToolRule.SAME_RETAINED_RESULT -> SAME_RETAINED_RESULT
                PublicToolRule.DETAIL_TARGET_KIND -> DETAIL_TARGET_KIND
                PublicToolRule.DETAIL_CURSOR_CONTROL -> DETAIL_CURSOR_CONTROL
            }
    }
}

@Serializable
internal enum class McpSchemaKeyword {
    TYPE,
    REQUIRED,
    ENUM,
    CONST,
    PATTERN,
    ADDITIONAL_PROPERTIES,
    ONE_OF,
    ANY_OF,
    MINIMUM,
    MAXIMUM,
    MIN_LENGTH,
    MAX_LENGTH,
    MIN_ITEMS,
    MAX_ITEMS,
    NONE;

    companion object {
        /** JSON Schema keywords are camelCase (`additionalProperties`); unknown keywords stay [NONE]. */
        fun from(raw: String?): McpSchemaKeyword =
            when (raw) {
                "type" -> TYPE
                "required" -> REQUIRED
                "enum" -> ENUM
                "const" -> CONST
                "pattern" -> PATTERN
                "additionalProperties" -> ADDITIONAL_PROPERTIES
                "oneOf" -> ONE_OF
                "anyOf" -> ANY_OF
                "minimum" -> MINIMUM
                "maximum" -> MAXIMUM
                "minLength" -> MIN_LENGTH
                "maxLength" -> MAX_LENGTH
                "minItems" -> MIN_ITEMS
                "maxItems" -> MAX_ITEMS
                else -> NONE
            }
    }
}

@Serializable
internal data class McpArgumentExample(val request: McpQueryExampleRequest? = null) {
    fun descriptionValue(): String = mcpWire.encodeToString(serializer(), this)

    companion object {
        fun querySymbols(): McpArgumentExample =
            McpArgumentExample(
                McpQueryExampleRequest(
                    source = McpQueryExampleSource(),
                    terminalStep = McpQueryExampleTerminalStep(),
                )
            )
    }
}

@Serializable
internal data class McpQueryExampleRequest(
    val type: String = "RUN",
    val source: McpQueryExampleSource,
    val terminalStep: McpQueryExampleTerminalStep,
)

@Serializable
internal data class McpQueryExampleSource(
    val type: String = "SEARCH_DECLARATIONS",
    val declarationName: String = "Name",
)

@Serializable internal data class McpQueryExampleTerminalStep(val type: String = "EMIT")

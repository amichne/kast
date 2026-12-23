// Generated from tools.schema.json by packaging/internal/query/generate-public-query.py. Do not edit.
@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
@file:Suppress("ConstructorParameterNaming")

package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.ProtocolCount
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryBindingNameDocument
import io.github.amichne.kast.protocol.contract.QueryEvidenceCursor
import io.github.amichne.kast.protocol.contract.QueryExecutionContinuation
import io.github.amichne.kast.protocol.contract.QueryExecutionModeDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateDocument
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryResultRowReference
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.TraversalStrategyDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import kotlinx.serialization.json.*

internal sealed interface PublicToolDocument { val verbose: Boolean }

@Serializable
internal enum class PublicToolFields {
    @SerialName("NAME") NAME,
    @SerialName("LOCATION") LOCATION,
    @SerialName("SIGNATURE") SIGNATURE,
    @SerialName("SOURCE") SOURCE,
}

@Serializable
internal enum class PublicToolValues {
    @SerialName("PUBLIC") PUBLIC,
    @SerialName("PROTECTED") PROTECTED,
    @SerialName("INTERNAL") INTERNAL,
    @SerialName("PRIVATE") PRIVATE,
    @SerialName("LOCAL") LOCAL,
}

@Serializable
internal enum class PublicToolField {
    @SerialName("NAME") NAME,
    @SerialName("KIND") KIND,
    @SerialName("FILE") FILE,
}

@Serializable
internal enum class PublicToolOperator {
    @SerialName("EQUALS") EQUALS,
    @SerialName("NOT_EQUALS") NOT_EQUALS,
    @SerialName("STARTS_WITH") STARTS_WITH,
    @SerialName("ENDS_WITH") ENDS_WITH,
}

@Serializable
internal enum class PublicToolRelation {
    @SerialName("REFERENCES") REFERENCES,
    @SerialName("CALLERS") CALLERS,
    @SerialName("CALLEES") CALLEES,
    @SerialName("IMPLEMENTATIONS") IMPLEMENTATIONS,
    @SerialName("INHERITORS") INHERITORS,
    @SerialName("OVERRIDES") OVERRIDES,
    @SerialName("SUPERS") SUPERS,
    @SerialName("TYPE_USES") TYPE_USES,
}

@Serializable
internal enum class PublicToolWalkDispatch {
    @SerialName("DECLARED") DECLARED,
    @SerialName("THROUGH_SUPERS") THROUGH_SUPERS,
}

@Serializable
internal enum class PublicToolRetention {
    @SerialName("DISCARD") DISCARD,
    @SerialName("RETAIN") RETAIN,
}

@Serializable
internal enum class PublicToolAcceptedCompleteness {
    @SerialName("COMPLETE") COMPLETE,
    @SerialName("PARTIAL") PARTIAL,
}

@Serializable
internal enum class PublicToolSourcePolicy {
    @SerialName("PRODUCTION_ONLY") PRODUCTION_ONLY,
    @SerialName("TEST_ONLY") TEST_ONLY,
    @SerialName("PRODUCTION_AND_TEST") PRODUCTION_AND_TEST,
}

@Serializable
internal enum class PublicToolGeneratedSources {
    @SerialName("EXCLUDE") EXCLUDE,
    @SerialName("INCLUDE") INCLUDE,
}

@Serializable
internal sealed interface PublicToolOutput

@Serializable
internal sealed interface PublicToolReadResultOutput

@Serializable
internal sealed interface PublicToolPredicate

@Serializable
internal sealed interface PublicToolWalkStrategy

@Serializable
internal sealed interface PublicToolScope

@Serializable
internal sealed interface PublicToolCompositionInput

@Serializable
internal sealed interface PublicToolSource

@Serializable
internal sealed interface PublicToolStep

@Serializable
internal sealed interface PublicToolJoinMode

@Serializable
internal sealed interface PublicToolAction

@Serializable
internal sealed interface PublicToolRetainedInput

@Serializable
internal sealed interface PublicToolExpansionScope

@Serializable
@SerialName("SYMBOL_REFS")
internal data class PublicToolReferenceSource(
    @SerialName("symbol_refs") val symbolRefs: BoundedProtocolList<ProtocolText>,
) : PublicToolCompositionInput, PublicToolSource

@Serializable
@SerialName("SYMBOLS")
internal data class PublicToolSymbolsOutput(
    val fields: BoundedProtocolList<PublicToolFields>,
) : PublicToolOutput, PublicToolReadResultOutput, PublicToolTraceOutput

@Serializable
@SerialName("OCCURRENCES")
internal data object PublicToolOccurrencesOutput : PublicToolOutput, PublicToolReadResultOutput

@Serializable
@SerialName("TRAVERSAL_RECORDS")
internal data object PublicToolTraversalRecordsOutput : PublicToolOutput, PublicToolReadResultOutput

@Serializable
@SerialName("VISIBILITY")
internal data class PublicToolVisibilityPredicate(
    val values: BoundedProtocolList<PublicToolValues>,
) : PublicToolPredicate

@Serializable
@SerialName("PRIMITIVE")
internal data class PublicToolPrimitivePredicate(
    val field: PublicToolField,
    val operator: PublicToolOperator,
    val value: ProtocolText,
) : PublicToolPredicate

@Serializable
@SerialName("WHERE")
internal data class PublicToolWhere(
    val predicate: PublicToolPredicate,
) : PublicToolStep

@Serializable
@SerialName("EXPAND_RELATION")
internal data class PublicToolExpandRelation(
    val relation: PublicToolRelation,
    @SerialName("expansion_scope") val expansionScope: PublicToolExpansionScope? = null,
) : PublicToolStep

@Serializable
@SerialName("BREADTH_FIRST")
internal data object PublicToolBreadthFirstStrategy : PublicToolWalkStrategy

@Serializable
@SerialName("BOUNDED_FAN_OUT")
internal data class PublicToolBoundedFanOutStrategy(
    @SerialName("maximum_edges_per_node") val maximumEdgesPerNode: Int? = null,
) : PublicToolWalkStrategy

@Serializable
@SerialName("WALK")
internal data class PublicToolWalk(
    val relation: PublicToolRelation,
    @SerialName("maximum_depth") val maximumDepth: ProtocolCount? = null,
    val strategy: PublicToolWalkStrategy? = null,
    @SerialName("expansion_scope") val expansionScope: PublicToolExpansionScope? = null,
    val dispatch: PublicToolWalkDispatch? = null,
) : PublicToolStep

@Serializable
@SerialName("DISTINCT_SYMBOLS")
internal data object PublicToolDistinctSymbols : PublicToolStep

@Serializable
@SerialName("PROJECT_BINDING")
internal data class PublicToolProjectBinding(
    val name: QueryBindingNameDocument,
) : PublicToolStep

@Serializable
internal data class PublicToolExecutionBudget(
    @SerialName("max_elapsed_ms") val maxElapsedMs: Long? = null,
    @SerialName("max_work_units") val maxWorkUnits: Long? = null,
    @SerialName("max_results") val maxResults: Int? = null,
    @SerialName("max_returned_bytes") val maxReturnedBytes: Long? = null,
)

@Serializable
@SerialName("CONCAT")
internal data class PublicToolConcat(
    val input: PublicToolCompositionInput,
) : PublicToolStep

@Serializable
@SerialName("INTERSECT")
internal data class PublicToolIntersect(
    val right: PublicToolRetainedInput,
) : PublicToolStep

@Serializable
@SerialName("UNION")
internal data class PublicToolUnion(
    val right: PublicToolRetainedInput,
) : PublicToolStep

@Serializable
@SerialName("DIFFERENCE")
internal data class PublicToolDifference(
    val right: PublicToolRetainedInput,
) : PublicToolStep

@Serializable
@SerialName("RESULT")
internal data class PublicToolResultSource(
    val result: QueryResultReference,
    @SerialName("row_ids") val rowIds: BoundedProtocolList<QueryResultRowReference>? = null,
) : PublicToolCompositionInput, PublicToolSource, PublicToolRetainedInput

@Serializable
@SerialName("RUN")
internal data class PublicToolRunAction(
    val source: PublicToolSource,
    val steps: BoundedProtocolList<PublicToolStep>? = null,
    @SerialName("terminal_step") val terminalStep: PublicToolTerminalStep,
    val retention: PublicToolRetention? = null,
    @SerialName("execution_budget") val executionBudget: PublicToolExecutionBudget? = null,
    @SerialName("execution_mode") val executionMode: QueryExecutionModeDocument? = null,
    @SerialName("declared_effects")
    val declaredEffects: io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument? = null,
    @SerialName("accepted_completeness") val acceptedCompleteness: PublicToolAcceptedCompleteness? = null,
) : PublicToolAction

@Serializable
@SerialName("RESUME")
internal data class PublicToolResumeAction(
    val continuation: io.github.amichne.kast.protocol.contract.QueryExecutionContinuation.Output,
    @SerialName("execution_budget") val executionBudget: PublicToolExecutionBudget? = null,
) : PublicToolAction

@Serializable
@SerialName("READ_RESULT")
internal data class PublicToolReadResultAction(
    val result: QueryResultReference,
    val cursor: QueryResultCursor? = null,
    val output: PublicToolReadResultOutput? = null,
    @SerialName("execution_budget") val executionBudget: PublicToolExecutionBudget? = null,
    @SerialName("evidence_cursor")
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val evidenceCursor: QueryEvidenceCursor? = null,
    val detail: io.github.amichne.kast.protocol.contract.QueryEntryDetailSelectorDocument? = null,
) : PublicToolAction

@Serializable
@SerialName("INNER")
internal data class PublicToolInnerJoinMode(
    @SerialName("left_name") val leftName: QueryBindingNameDocument,
    @SerialName("right_name") val rightName: QueryBindingNameDocument,
) : PublicToolJoinMode

@Serializable
@SerialName("SEMI")
internal data object PublicToolSemiJoinMode : PublicToolJoinMode

@Serializable
@SerialName("ANTI")
internal data object PublicToolAntiJoinMode : PublicToolJoinMode

@Serializable
@SerialName("JOIN")
internal data class PublicToolJoin(
    val mode: PublicToolJoinMode,
    val right: PublicToolRetainedInput,
) : PublicToolStep

@Serializable
@SerialName("BINDING_ROWS")
internal data object PublicToolBindingRowsOutput : PublicToolOutput, PublicToolReadResultOutput

@Serializable
@SerialName("VALUE_PATHS")
internal data object PublicToolValuePathsOutput : PublicToolOutput, PublicToolReadResultOutput

@Serializable
internal data class PublicToolQuerySymbols(
    val request: PublicToolAction,
    override val verbose: Boolean = false,
) : PublicToolDocument

@Serializable
internal data class PublicToolCheckDiagnostics(
    @SerialName("relative_path") val relativePath: ProtocolText,
    @SerialName("max_diagnostics") val maxDiagnostics: Int? = null,
    val continuation: ProtocolText? = null,
    @SerialName("execution_budget") val executionBudget: PublicToolExecutionBudget? = null,
    override val verbose: Boolean = false,
) : PublicToolDocument

@Serializable
internal data class PublicToolAddDeclaration(
    @SerialName("exact_target") val exactTarget: ProtocolText,
    val declaration: ProtocolText,
    override val verbose: Boolean = false,
) : PublicToolDocument

@Serializable
internal data class PublicToolReplaceBody(
    @SerialName("exact_target") val exactTarget: ProtocolText,
    val body: ProtocolText,
    override val verbose: Boolean = false,
) : PublicToolDocument

internal object PublicToolDefaults {
    const val sourceMaxLines = 40
    const val sourceBeforeLines = 5
    const val sourceAfterLines = 5
    val nameMatch = PublicToolNameMatch.EXACT
    val localDeclarations = PublicToolLocalDeclarations.EXCLUDE
    val executionMode = QueryExecutionModeDocument.RUNNER_CONTROLLED
    const val includeSubdirectories = true
    const val includeSubpackages = true
    const val maximumEdgesPerNode = 32
    val declarationKinds =
        toolDefault(BoundedProtocolList.create(PublicToolDeclarationKinds.entries.toList()))
    val output: QueryOutputDocument.Symbols =
        QueryOutputDocument.Symbols(
            toolDefault(
                BoundedProtocolList.create(
                    listOf(
                        QuerySymbolFieldDocument.NAME,
                        QuerySymbolFieldDocument.LOCATION,
                    )
                )
            )
        )
    val steps: BoundedProtocolList<PublicToolStep> = toolDefault(BoundedProtocolList.create(emptyList()))
    const val maxDiagnostics = 100
    val executionBudget = PublicToolExecutionBudget()
    val scope: PublicToolScope = PublicToolDirectoryScope(toolDefault(ProtocolText.parse(".")), true)
}

internal fun decodePublicTool(identity: PublicToolIdentity, raw: JsonElement, json: Json): PublicToolDocument = when (identity) {
    PublicToolIdentity.QUERY_SYMBOLS -> json.decodeFromJsonElement(PublicToolQuerySymbols.serializer(), raw)
    PublicToolIdentity.CHECK_DIAGNOSTICS -> json.decodeFromJsonElement(PublicToolCheckDiagnostics.serializer(), raw)
    PublicToolIdentity.ADD_DECLARATION -> json.decodeFromJsonElement(PublicToolAddDeclaration.serializer(), raw)
    PublicToolIdentity.REPLACE_BODY -> json.decodeFromJsonElement(PublicToolReplaceBody.serializer(), raw)
}

internal fun encodePublicTool(value: PublicToolDocument, json: Json): JsonElement = when (value) {
    is PublicToolQuerySymbols -> json.encodeToJsonElement(PublicToolQuerySymbols.serializer(), value)
    is PublicToolCheckDiagnostics -> json.encodeToJsonElement(PublicToolCheckDiagnostics.serializer(), value)
    is PublicToolAddDeclaration -> json.encodeToJsonElement(PublicToolAddDeclaration.serializer(), value)
    is PublicToolReplaceBody -> json.encodeToJsonElement(PublicToolReplaceBody.serializer(), value)
}

private fun <T> toolDefault(value: Refinement<T, *>): T = when (value) {
    is Refinement.Refined -> value.value
    is Refinement.Rejected -> error("Invalid authored public tool default")
}

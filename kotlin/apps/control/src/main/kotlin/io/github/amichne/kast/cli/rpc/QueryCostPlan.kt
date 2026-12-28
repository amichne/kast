package io.github.amichne.kast.cli.rpc

import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QuerySetOperandDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.SymbolDiscoveryMatchDocument
import io.github.amichne.kast.protocol.contract.TraversalExtentDocument
import io.github.amichne.kast.protocol.contract.setOperand
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal sealed interface QueryCostPlanReply {
    @Serializable
    @SerialName("PLANNED")
    @OptIn(ExperimentalSerializationApi::class)
    data class Planned(
        val request: QueryRunRequest.Run,
        val advice: List<QueryCostAdvice>,
        @EncodeDefault(EncodeDefault.Mode.ALWAYS) val basis: QueryCostPlanBasis = QueryCostPlanBasis.REQUEST_SHAPE_ONLY,
        @EncodeDefault(EncodeDefault.Mode.ALWAYS) val estimate: QueryCostEstimate = QueryCostEstimate.NOT_MEASURED,
    ) : QueryCostPlanReply

    @Serializable @SerialName("REJECTED") data class Rejected(val failure: QueryCostPlanFailure) : QueryCostPlanReply
}

@Serializable
internal enum class QueryCostPlanBasis {
    REQUEST_SHAPE_ONLY
}

@Serializable
internal enum class QueryCostEstimate {
    NOT_MEASURED
}

@Serializable
internal enum class QueryCostPlanFailure {
    RUN_REQUIRED
}

@Serializable
internal enum class QueryCostAdvice {
    NARROW_DISCOVERY_SCOPE,
    USE_EXACT_NAME_OR_REFERENCE,
    RESTRICT_DECLARATION_KINDS,
    SET_EXPANSION_DOMAIN,
    TRACE_HAS_MULTIPLE_RELATION_PHASES,
    EXHAUSTIVE_WALK_HAS_NO_DEPTH_LIMIT,
    LATE_FILTER_DOES_NOT_NARROW_DISCOVERY,
}

internal fun QueryRunRequest.Run.costAdvice(): List<QueryCostAdvice> = costAdvice(from, steps.values).distinct()

/** A sub-query reads the workspace in the same invocation, so its shape costs as much as the outer one. */
private fun costAdvice(from: QueryFromDocument, steps: List<QueryStepDocument>): List<QueryCostAdvice> =
    from.costAdvice() + steps.flatMap { it.costAdvice(from) + it.subqueryAdvice() }

private fun QueryStepDocument.subqueryAdvice(): List<QueryCostAdvice> =
    when (val operand = setOperand()) {
        is QuerySetOperandDocument.Query -> costAdvice(operand.query.from, operand.query.steps.values)
        is QueryFromDocument.Result,
        null -> emptyList()
    }

private fun QueryFromDocument.costAdvice(): List<QueryCostAdvice> = buildList {
    when (val source = this@costAdvice) {
        is QueryFromDocument.Symbols -> {
            discoveryAdvice(source.scope, source.declarationKinds.values.size)
            when (val match = source.match) {
                QueryMatchDocument.All -> add(QueryCostAdvice.USE_EXACT_NAME_OR_REFERENCE)
                is QueryMatchDocument.Name ->
                    if (match.matching == SymbolDiscoveryMatchDocument.FUZZY)
                        add(QueryCostAdvice.USE_EXACT_NAME_OR_REFERENCE)
                is QueryMatchDocument.TextWord -> Unit
            }
        }
        is QueryFromDocument.TextWord -> discoveryAdvice(source.scope, source.declarationKinds.values.size)
        is QueryFromDocument.Library,
        is QueryFromDocument.DeclarationKey,
        is QueryFromDocument.Impact,
        is QueryFromDocument.Location,
        is QueryFromDocument.References,
        is QueryFromDocument.Result -> Unit
    }
}

private fun QueryStepDocument.costAdvice(source: QueryFromDocument): List<QueryCostAdvice> = buildList {
    when (val step = this@costAdvice) {
        is QueryStepDocument.Trace -> {
            expansionAdvice(step.expansionScope)
            add(QueryCostAdvice.TRACE_HAS_MULTIPLE_RELATION_PHASES)
        }
        is QueryStepDocument.Related -> expansionAdvice(step.expansionScope)
        is QueryStepDocument.Walk -> {
            expansionAdvice(step.expansionScope)
            when (step.extent) {
                TraversalExtentDocument.Exhaustive -> add(QueryCostAdvice.EXHAUSTIVE_WALK_HAS_NO_DEPTH_LIMIT)
                is TraversalExtentDocument.ThroughDepth -> Unit
            }
        }
        is QueryStepDocument.Where ->
            when (source) {
                is QueryFromDocument.Symbols,
                is QueryFromDocument.TextWord -> add(QueryCostAdvice.LATE_FILTER_DOES_NOT_NARROW_DISCOVERY)
                is QueryFromDocument.Library,
                is QueryFromDocument.DeclarationKey,
                is QueryFromDocument.Impact,
                is QueryFromDocument.Location,
                is QueryFromDocument.References,
                is QueryFromDocument.Result -> Unit
            }
        is QueryStepDocument.Concat,
        is QueryStepDocument.Difference,
        QueryStepDocument.Distinct,
        is QueryStepDocument.Intersect,
        is QueryStepDocument.Join,
        is QueryStepDocument.ProjectBinding,
        is QueryStepDocument.Union -> Unit
    }
}

private fun MutableList<QueryCostAdvice>.discoveryAdvice(scope: QueryScopeDocument, declarationKinds: Int) {
    val directory = scope.directory
    val unrestrictedDirectory =
        directory == null ||
            directory.path.value == "." && directory.containment == QueryContainmentDocument.DESCENDANTS
    if (scope.packageName == null && unrestrictedDirectory) add(QueryCostAdvice.NARROW_DISCOVERY_SCOPE)
    if (declarationKinds > 1) add(QueryCostAdvice.RESTRICT_DECLARATION_KINDS)
}

private fun MutableList<QueryCostAdvice>.expansionAdvice(scope: QueryExpansionScopeDocument) {
    when (scope) {
        QueryExpansionScopeDocument.Workspace -> add(QueryCostAdvice.SET_EXPANSION_DOMAIN)
        QueryExpansionScopeDocument.RetainedSeed,
        is QueryExpansionScopeDocument.Sources -> Unit
    }
}

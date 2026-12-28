package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QuerySetOperandDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySubqueryDocument
import io.github.amichne.kast.protocol.contract.QuerySubqueryFailure
import io.github.amichne.kast.protocol.contract.QuerySubquerySourceDocument

internal fun PublicToolSource.lower(): Refinement<QueryFromDocument, PublicToolInputFailure> =
    when (this) {
        is PublicToolImpactSource -> Refinement.Refined(lowerImpactSource())
        is PublicToolSubquerySource -> lowerSubquerySource()
    }

private fun PublicToolSubquerySource.lowerSubquerySource():
    Refinement<QuerySubquerySourceDocument, PublicToolInputFailure> =
    when (this) {
        is PublicToolLocationSource ->
            when (WorkspaceRelativePath.parse(file.value)) {
                is Refinement.Rejected ->
                    rejected(PublicToolParameter.LOCATION_FILE, PublicToolRule.WORKSPACE_RELATIVE_PATH)
                is Refinement.Refined ->
                    if (file.value == "." || offset < 0) {
                        rejected(PublicToolParameter.LOCATION_FILE, PublicToolRule.WORKSPACE_RELATIVE_PATH)
                    } else {
                        Refinement.Refined(QueryFromDocument.Location(file, proven(ProtocolOffset.parse(offset))))
                    }
            }
        is PublicToolSearchSource -> lowerSearchSource()
        is PublicToolTextSource -> lowerTextSource()
        is PublicToolLibrarySource -> lowerLibrarySource()
        is PublicToolDeclarationKeySource -> lowerDeclarationKeySource()
        is PublicToolAllSource ->
            when (val scope = (scope ?: PublicToolDefaults.scope).lowerDiscoveryScope()) {
                is Refinement.Rejected -> scope
                is Refinement.Refined ->
                    Refinement.Refined(
                        QueryFromDocument.Symbols(
                            QueryMatchDocument.All,
                            scope.value,
                            bounded(
                                declarationKinds?.values?.map { it.lowerDiscoveryKind() }
                                    ?: PublicToolDefaults.declarationKinds.values.map { it.lowerDiscoveryKind() }
                            ),
                        )
                    )
            }
        is PublicToolReferenceSource -> Refinement.Refined(lowerReferences())
        is PublicToolResultSource -> Refinement.Refined(lowerResult())
    }

internal fun PublicToolReferenceSource.lowerReferences(): QueryFromDocument.References =
    QueryFromDocument.References(
        bounded(
            symbolRefs.values.map {
                // The exact-reference owner admits authenticity, generation and workspace at execution.
                QueryReferenceDocument.ExactSymbol(it)
            }
        )
    )

internal fun PublicToolResultSource.lowerResult(): QueryFromDocument.Result = QueryFromDocument.Result(result, rowIds)

/** The step that compares its rows with this operand, or the first reason that the operand gives no declarations. */
internal fun PublicToolSetOperand.lowerOperand(
    step: (QuerySetOperandDocument) -> QueryStepDocument
): Refinement<QueryStepDocument, PublicToolInputFailure> =
    when (this) {
        is PublicToolResultSource -> Refinement.Refined(step(lowerResult()))
        is PublicToolSubquery ->
            when (val query = lowerSubquery()) {
                is Refinement.Refined -> Refinement.Refined(step(QuerySetOperandDocument.Query(query.value)))
                is Refinement.Rejected -> query
            }
    }

private fun PublicToolSubquery.lowerSubquery(): Refinement<QuerySubqueryDocument, PublicToolInputFailure> {
    val from =
        when (val lowered = source.lowerSubquerySource()) {
            is Refinement.Refined -> lowered.value
            is Refinement.Rejected -> return lowered
        }
    val transformations =
        when (val lowered = (steps ?: PublicToolDefaults.steps).values.lower()) {
            is Refinement.Refined -> lowered.value
            is Refinement.Rejected -> return lowered
        }
    return when (val query = QuerySubqueryDocument.create(from, bounded(transformations))) {
        is Refinement.Refined -> query
        is Refinement.Rejected -> rejected(PublicToolParameter.SUBQUERY, query.failure.rule())
    }
}

private fun QuerySubqueryFailure.rule(): PublicToolRule =
    when (this) {
        QuerySubqueryFailure.TRACE_STEP,
        QuerySubqueryFailure.BINDING_ROWS -> PublicToolRule.SUBQUERY_DECLARATIONS
        QuerySubqueryFailure.PROJECTION_WITHOUT_JOIN,
        QuerySubqueryFailure.UNKNOWN_BINDING_NAME -> PublicToolRule.SUBQUERY_BINDING
        QuerySubqueryFailure.NESTED_TOO_DEEPLY -> PublicToolRule.SUBQUERY_DEPTH
    }

private fun rejected(parameter: PublicToolParameter, rule: PublicToolRule) =
    Refinement.Rejected(PublicToolInputFailure.Parameter(parameter, rule))

private fun <T> bounded(values: List<T>): BoundedProtocolList<T> = proven(BoundedProtocolList.create(values))

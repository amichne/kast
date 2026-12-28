package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement

data class QueryExactLocationDocument(
    val file: ProtocolText,
    val range: SourceRangeDocument,
    /** UTF-16 offset of the declaration name when the source supplies an identifier. */
    val nameOffset: ProtocolOffset? = null,
) {
    init {
        require(nameOffset == null || nameOffset.value in range.startInclusive.value until range.endExclusive.value)
    }
}

/** A bounded discovery location without an issuable candidate selector. */
data class QueryRefinementLocationDocument(val file: ProtocolText, val offset: ProtocolOffset)

enum class QueryBindingRowDocumentFailure {
    DUPLICATE_NAME,
    DIFFERENT_SYMBOL_IDENTITIES,
    UNPROVEN_OCCURRENCE,
    NESTED_ROW_ID,
}

sealed interface QueryResultItemDocument {
    data class DeferredDetail(
        val detail: QueryDeferredDetailDocument,
        override val rowId: QueryResultRowReference? = null,
    ) : QueryResultItemDocument

    data class ImpactWitness(val item: ImpactWitnessItemDocument) : QueryResultItemDocument {
        override val rowId: QueryResultRowReference?
            get() = null
    }

    val rowId: QueryResultRowReference?

    data class ValuePath(val path: ImpactPathDocument, override val rowId: QueryResultRowReference? = null) :
        QueryResultItemDocument

    data class ExactSymbol(
        val ref: QueryReferenceDocument.ExactSymbol,
        val kind: SymbolKindDocument,
        val name: ProtocolText?,
        val location: QueryExactLocationDocument?,
        val signature: CompilerSignatureDocument?,
        val connections: BoundedProtocolList<RelationFactDocument>,
        val symbolId: SymbolIdDocument,
        val source: QuerySourceWindowDocument? = null,
        override val rowId: QueryResultRowReference? = null,
        val matches: BoundedProtocolList<QueryTextMatchDocument>? = null,
        val facts: QueryDeclarationFactsDocument? = null,
        val key: QuerySymbolKeyDocument? = null,
    ) : QueryResultItemDocument

    data class Occurrence(
        val ref: QueryReferenceDocument.ExactSymbol,
        val relation: RelationFactDocument,
        override val rowId: QueryResultRowReference? = null,
        val producer: QueryOccurrenceProducerDocument = QueryOccurrenceProducerDocument.None,
    ) : QueryResultItemDocument

    data class ReferenceOccurrence(
        val ref: QueryReferenceDocument.ExactSymbol,
        val occurrence: RelationReferenceOccurrenceDocument,
        override val rowId: QueryResultRowReference? = null,
    ) : QueryResultItemDocument

    data class TraversalRecord(
        val ref: QueryReferenceDocument.ExactSymbol,
        val record: TraversalRecordDocument,
        override val rowId: QueryResultRowReference? = null,
    ) : QueryResultItemDocument

    /** One inner-join pair; neither cell nor repeated pair occurrences are collapsed. */
    @ConsistentCopyVisibility
    data class BindingRow
    private constructor(
        val left: QueryBindingCellDocument,
        val right: QueryBindingCellDocument,
        override val rowId: QueryResultRowReference? = null,
    ) : QueryResultItemDocument {
        fun withRowId(value: QueryResultRowReference): BindingRow = copy(rowId = value)

        companion object {
            fun create(
                left: QueryBindingCellDocument,
                right: QueryBindingCellDocument,
                rowId: QueryResultRowReference? = null,
            ): Refinement<BindingRow, QueryBindingRowDocumentFailure> =
                when {
                    left.name == right.name -> Refinement.Rejected(QueryBindingRowDocumentFailure.DUPLICATE_NAME)
                    left.symbol.symbolId != right.symbol.symbolId ->
                        Refinement.Rejected(QueryBindingRowDocumentFailure.DIFFERENT_SYMBOL_IDENTITIES)
                    left.symbol.rowId != null || right.symbol.rowId != null ->
                        Refinement.Rejected(QueryBindingRowDocumentFailure.NESTED_ROW_ID)
                    !left.hasEstablishedOccurrence() || !right.hasEstablishedOccurrence() ->
                        Refinement.Rejected(QueryBindingRowDocumentFailure.UNPROVEN_OCCURRENCE)
                    else -> Refinement.Refined(BindingRow(left, right, rowId))
                }
        }
    }
}

private fun QueryBindingCellDocument.hasEstablishedOccurrence(): Boolean =
    when (this) {
        is QueryBindingCellDocument.Symbol -> true
        is QueryBindingCellDocument.Occurrence -> relation in symbol.connections.values
    }

/** A relation omission retains the exact subject and meaning that produced it. */
data class QueryRelationOmissionDocument(
    val subject: QueryReferenceDocument.ExactSymbol,
    val relation: RelationKindDocument,
    val evidence: RelationOmissionDocument,
) {
    companion object {
        val Empty: BoundedProtocolList<QueryRelationOmissionDocument> =
            (BoundedProtocolList.create(emptyList<QueryRelationOmissionDocument>()) as Refinement.Refined).value
    }
}

sealed interface QueryItemFailureDocument {
    data class Refinement(
        val location: QueryRefinementLocationDocument,
        val reason: QueryExactFailureDocument,
    ) : QueryItemFailureDocument

    data class ExactReference(
        val ref: QueryReferenceDocument.ExactSymbol,
        val reason: QueryExactFailureDocument,
    ) : QueryItemFailureDocument

    data class Predicate(
        val ref: QueryReferenceDocument.ExactSymbol,
        val reason: QueryPredicateFailureDocument,
    ) : QueryItemFailureDocument

    data class Source(
        val ref: QueryReferenceDocument.ExactSymbol,
        val reason: QuerySourceFailureDocument,
    ) : QueryItemFailureDocument

    data class Facts(
        val ref: QueryReferenceDocument.ExactSymbol,
        val reason: QueryFactsFailureDocument,
    ) : QueryItemFailureDocument

    data class SourceEnumerationIncomplete(
        val ref: QueryReferenceDocument.ExactSymbol,
        val qualification: SourceReadQualification,
    ) : QueryItemFailureDocument

    data class Relation(
        val ref: QueryReferenceDocument.ExactSymbol,
        val relation: RelationKindDocument,
        val reason: QueryRelationFailureDocument,
    ) : QueryItemFailureDocument

    data class Walk(
        val ref: QueryReferenceDocument.ExactSymbol,
        val relation: RelationKindDocument,
        val reason: QueryWalkFailureDocument,
    ) : QueryItemFailureDocument
}

sealed interface QueryWalkFailureDocument {
    data class OneHop(val reason: QueryRelationFailureDocument) : QueryWalkFailureDocument

    data object RequiredEvidenceUnavailable : QueryWalkFailureDocument

    data object RequiredEvidenceStale : QueryWalkFailureDocument

    data object ReaderContractViolation : QueryWalkFailureDocument

    data object TraversalContractViolation : QueryWalkFailureDocument
}

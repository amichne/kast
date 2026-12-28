@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolStringConstraint
import io.github.amichne.kast.protocol.contract.QueryBindingCellDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultRowReference
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import io.github.amichne.kast.protocol.contract.RelationFactDocument
import io.github.amichne.kast.protocol.wire.QueryTextMatchWireDocument
import io.github.amichne.kast.protocol.wire.RelationReferenceOccurrenceWireDocument
import io.github.amichne.kast.protocol.wire.SymbolKindWireDocument
import io.github.amichne.kast.protocol.wire.toWireDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal sealed interface QueryResultItemCliDocument {
    @Serializable
    @SerialName("DEFERRED_DETAIL")
    data class DeferredDetail(
        val detail: io.github.amichne.kast.protocol.contract.QueryDeferredDetailDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @ProtocolStringConstraint(pattern = QueryResultRowReference.SERIALIZED_PATTERN)
        @SerialName("row_id")
        val rowId: io.github.amichne.kast.protocol.contract.QueryResultRowReference? = null,
    ) : QueryResultItemCliDocument

    @Serializable
    @SerialName("EXACT_SYMBOL_NODE")
    data class ExactSymbolNode(
        @ProtocolStringConstraint(pattern = "^node:v1:[0-9a-f]{64}$") val node: String,
        val kind: SymbolKindWireDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER) val name: String? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val location: QueryExactLocationCliDocument? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val signature: CompilerSignatureCliDocument? = null,
        val connections: List<String>,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val source: QuerySourceWindowCliDocument? = null,
        @SerialName("row_id")
        @ProtocolStringConstraint(pattern = QueryResultRowReference.SERIALIZED_PATTERN)
        val rowId: String,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(maximumItems = 1000)
        val matches: List<QueryTextMatchWireDocument>? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val facts: io.github.amichne.kast.protocol.contract.QueryDeclarationFactsDocument? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val key: QuerySymbolKeyDocument? = null,
    ) : QueryResultItemCliDocument

    @Serializable
    @SerialName("REFERENCE_EDGE")
    data class ReferenceEdge(
        @SerialName("row_id")
        @ProtocolStringConstraint(pattern = QueryResultRowReference.SERIALIZED_PATTERN)
        val rowId: String,
        @ProtocolStringConstraint(pattern = "^witness:v1:[0-9a-f]{64}$") val witness: String,
    ) : QueryResultItemCliDocument

    @Serializable
    @SerialName("IMPACT_WITNESS")
    data class ImpactWitness(val item: io.github.amichne.kast.protocol.contract.ImpactWitnessItemDocument) :
        QueryResultItemCliDocument

    @Serializable
    @SerialName("VALUE_PATH")
    data class ValuePath(
        val path: io.github.amichne.kast.protocol.contract.ImpactPathDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        @ProtocolStringConstraint(pattern = QueryResultRowReference.SERIALIZED_PATTERN)
        val rowId: String? = null,
    ) : QueryResultItemCliDocument

    @Serializable
    @SerialName("EXACT_SYMBOL")
    data class ExactSymbol(
        @ProtocolStringConstraint(pattern = "^exact:v[2345]:") val ref: String,
        val kind: SymbolKindWireDocument,
        val name: String?,
        val location: QueryExactLocationCliDocument?,
        val signature: CompilerSignatureCliDocument?,
        val connections: List<RelationFactCliDocument>,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val source: QuerySourceWindowCliDocument? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        @ProtocolStringConstraint(pattern = QueryResultRowReference.SERIALIZED_PATTERN)
        val rowId: String? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(maximumItems = 1000)
        val matches: List<QueryTextMatchWireDocument>? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val facts: io.github.amichne.kast.protocol.contract.QueryDeclarationFactsDocument? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val key: QuerySymbolKeyDocument? = null,
    ) : QueryResultItemCliDocument

    @Serializable
    @SerialName("OCCURRENCE")
    data class Occurrence(
        @ProtocolStringConstraint(pattern = "^exact:v[2345]:") val ref: String,
        val relation: RelationFactCliDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        @ProtocolStringConstraint(pattern = QueryResultRowReference.SERIALIZED_PATTERN)
        val rowId: String? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("producer_seed")
        val producerSeed: io.github.amichne.kast.protocol.contract.QueryImpactProducerDocument? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("producer_seed_unavailable")
        val producerSeedUnavailable: io.github.amichne.kast.protocol.contract.QueryProducerSeedUnavailableDocument? =
            null,
    ) : QueryResultItemCliDocument

    @Serializable
    @SerialName("REFERENCE_OCCURRENCE")
    data class ReferenceOccurrence(
        @ProtocolStringConstraint(pattern = "^exact:v[2345]:") val ref: String,
        val occurrence: RelationReferenceOccurrenceWireDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        @ProtocolStringConstraint(pattern = QueryResultRowReference.SERIALIZED_PATTERN)
        val rowId: String? = null,
    ) : QueryResultItemCliDocument

    @Serializable
    @SerialName("TRAVERSAL_RECORD")
    data class TraversalRecord(
        @ProtocolStringConstraint(pattern = "^exact:v[2345]:") val ref: String,
        val record: QueryTraversalRecordCliDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        @ProtocolStringConstraint(pattern = QueryResultRowReference.SERIALIZED_PATTERN)
        val rowId: String? = null,
    ) : QueryResultItemCliDocument

    @Serializable
    @SerialName("BINDING_ROW")
    data class BindingRow(
        val left: QueryBindingCellCliDocument,
        val right: QueryBindingCellCliDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        @ProtocolStringConstraint(pattern = QueryResultRowReference.SERIALIZED_PATTERN)
        val rowId: String? = null,
    ) : QueryResultItemCliDocument
}

@Serializable
internal sealed interface QueryBindingCellCliDocument {
    @Serializable
    @SerialName("SYMBOL")
    data class Symbol(
        @ProtocolStringConstraint(pattern = "^[A-Za-z][A-Za-z0-9_]{0,63}$", maximumLength = 64) val name: String,
        val symbol: QueryResultItemCliDocument.ExactSymbol,
    ) : QueryBindingCellCliDocument

    @Serializable
    @SerialName("OCCURRENCE")
    data class Occurrence(
        @ProtocolStringConstraint(pattern = "^[A-Za-z][A-Za-z0-9_]{0,63}$", maximumLength = 64) val name: String,
        val symbol: QueryResultItemCliDocument.ExactSymbol,
        val relation: RelationFactCliDocument,
    ) : QueryBindingCellCliDocument
}

@Serializable
internal data class QuerySourceWindowCliDocument(
    val text: String,
    @io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint(minimum = 1)
    @SerialName("start_line")
    val startLine: Long,
    @io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint(minimum = 1)
    @SerialName("end_line")
    val endLine: Long,
)

@Serializable
internal data class QueryExactLocationCliDocument(
    @Serializable(with = io.github.amichne.kast.protocol.contract.WorkspaceFileSerializer::class) val file: String,
    val range: SourceRangeCliDocument,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("name_offset")
    val nameOffset: ProtocolOffset? = null,
)

internal fun QueryResultItemDocument.toCliDocument(): QueryResultItemCliDocument =
    when (this) {
        is QueryResultItemDocument.DeferredDetail -> QueryResultItemCliDocument.DeferredDetail(detail, rowId)
        is QueryResultItemDocument.ImpactWitness -> QueryResultItemCliDocument.ImpactWitness(item)
        is QueryResultItemDocument.ValuePath -> QueryResultItemCliDocument.ValuePath(path, rowId?.value)
        is QueryResultItemDocument.ExactSymbol -> toExactCliDocument()
        is QueryResultItemDocument.Occurrence ->
            QueryResultItemCliDocument.Occurrence(
                ref.toCliDocument(),
                relation.toCliDocument(),
                rowId?.value,
                (producer as? io.github.amichne.kast.protocol.contract.QueryOccurrenceProducerDocument.Seed)?.seed,
                (producer as? io.github.amichne.kast.protocol.contract.QueryOccurrenceProducerDocument.Unavailable)
                    ?.reason,
            )
        is QueryResultItemDocument.ReferenceOccurrence ->
            QueryResultItemCliDocument.ReferenceOccurrence(
                ref.toCliDocument(),
                occurrence.toWireDocument(),
                rowId?.value,
            )
        is QueryResultItemDocument.TraversalRecord ->
            QueryResultItemCliDocument.TraversalRecord(ref.toCliDocument(), record.toQueryCliDocument(), rowId?.value)
        is QueryResultItemDocument.BindingRow ->
            QueryResultItemCliDocument.BindingRow(left.toCliDocument(), right.toCliDocument(), rowId?.value)
    }

private fun QueryResultItemDocument.ExactSymbol.toExactCliDocument(): QueryResultItemCliDocument.ExactSymbol =
    QueryResultItemCliDocument.ExactSymbol(
        ref = ref.toCliDocument(),
        kind = kind.toWireDocument(),
        name = name?.value,
        location =
            location?.let {
                QueryExactLocationCliDocument(
                    it.file.value,
                    SourceRangeCliDocument(it.range.startInclusive.value, it.range.endExclusive.value),
                    it.nameOffset,
                )
            },
        signature = signature?.toCliDocument(),
        connections = connections.values.map(RelationFactDocument::toCliDocument),
        source =
            source?.let {
                QuerySourceWindowCliDocument(
                    it.text.value,
                    it.lines.startInclusive.value,
                    it.lines.endInclusive.value,
                )
            },
        rowId = rowId?.value,
        matches = matches?.values?.map { it.toWireDocument() },
        facts = facts,
        key = key,
    )

private fun QueryBindingCellDocument.toCliDocument(): QueryBindingCellCliDocument =
    when (this) {
        is QueryBindingCellDocument.Symbol ->
            QueryBindingCellCliDocument.Symbol(
                name.value,
                symbol.toExactCliDocument(),
            )
        is QueryBindingCellDocument.Occurrence ->
            QueryBindingCellCliDocument.Occurrence(
                name.value,
                symbol.toExactCliDocument(),
                relation.toCliDocument(),
            )
    }

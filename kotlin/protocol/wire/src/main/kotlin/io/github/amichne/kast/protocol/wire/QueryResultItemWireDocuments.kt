@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryBindingCellDocument
import io.github.amichne.kast.protocol.contract.QueryBindingNameDocument
import io.github.amichne.kast.protocol.contract.QueryExactLocationDocument
import io.github.amichne.kast.protocol.contract.QueryOccurrenceProducerDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultRowReference
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import io.github.amichne.kast.protocol.contract.QueryTextMatchDocument
import io.github.amichne.kast.protocol.contract.RelationFactDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal sealed interface QueryResultItemWireDocument {
    @Serializable
    @SerialName("DEFERRED_DETAIL")
    data class DeferredDetail(
        val detail: io.github.amichne.kast.protocol.contract.QueryDeferredDetailDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        val rowId: io.github.amichne.kast.protocol.contract.QueryResultRowReference? = null,
    ) : QueryResultItemWireDocument

    @Serializable
    @SerialName("IMPACT_WITNESS")
    data class ImpactWitness(val item: io.github.amichne.kast.protocol.contract.ImpactWitnessItemDocument) :
        QueryResultItemWireDocument

    @Serializable
    @SerialName("VALUE_PATH")
    data class ValuePath(
        val path: io.github.amichne.kast.protocol.contract.ImpactPathDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        val rowId: String? = null,
    ) : QueryResultItemWireDocument

    @Serializable
    @SerialName("EXACT_SYMBOL")
    data class ExactSymbol(
        val ref: QueryReferenceWireDocument.ExactSymbol,
        val kind: SymbolKindWireDocument,
        val name: String?,
        val location: QueryExactLocationWireDocument?,
        val signature: CompilerSignatureWireDocument?,
        val connections: List<RelationFactWireDocument>,
        @SerialName("symbol_id") val symbolId: String,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val source: QuerySourceWindowWireDocument? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        val rowId: String? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @io.github.amichne.kast.protocol.contract.ProtocolCollectionConstraint(maximumItems = 1000)
        val matches: List<QueryTextMatchWireDocument>? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val facts: io.github.amichne.kast.protocol.contract.QueryDeclarationFactsDocument? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        val key: QuerySymbolKeyDocument? = null,
    ) : QueryResultItemWireDocument

    @Serializable
    @SerialName("OCCURRENCE")
    data class Occurrence(
        val ref: QueryReferenceWireDocument.ExactSymbol,
        val relation: RelationFactWireDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        val rowId: String? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("producer_seed")
        val producerSeed: io.github.amichne.kast.protocol.contract.QueryImpactProducerDocument? = null,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("producer_seed_unavailable")
        val producerSeedUnavailable: io.github.amichne.kast.protocol.contract.QueryProducerSeedUnavailableDocument? =
            null,
    ) : QueryResultItemWireDocument

    @Serializable
    @SerialName("REFERENCE_OCCURRENCE")
    data class ReferenceOccurrence(
        val ref: QueryReferenceWireDocument.ExactSymbol,
        val occurrence: RelationReferenceOccurrenceWireDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        val rowId: String? = null,
    ) : QueryResultItemWireDocument

    @Serializable
    @SerialName("TRAVERSAL_RECORD")
    data class TraversalRecord(
        val ref: QueryReferenceWireDocument.ExactSymbol,
        val record: TraversalRecordWireDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        val rowId: String? = null,
    ) : QueryResultItemWireDocument

    @Serializable
    @SerialName("BINDING_ROW")
    data class BindingRow(
        val left: QueryBindingCellWireDocument,
        val right: QueryBindingCellWireDocument,
        @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
        @SerialName("row_id")
        val rowId: String? = null,
    ) : QueryResultItemWireDocument
}

@Serializable
internal sealed interface QueryBindingCellWireDocument {
    @Serializable
    @SerialName("SYMBOL")
    data class Symbol(
        val name: QueryBindingNameDocument,
        val symbol: QueryResultItemWireDocument.ExactSymbol,
    ) : QueryBindingCellWireDocument

    @Serializable
    @SerialName("OCCURRENCE")
    data class Occurrence(
        val name: QueryBindingNameDocument,
        val symbol: QueryResultItemWireDocument.ExactSymbol,
        val relation: RelationFactWireDocument,
    ) : QueryBindingCellWireDocument
}

@Serializable
internal data class QueryExactLocationWireDocument(
    val file: String,
    val range: SourceRangeWireDocument,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @SerialName("name_offset")
    val nameOffset: ProtocolOffset? = null,
)

internal fun QueryResultItemDocument.toWire(): QueryResultItemWireDocument =
    when (this) {
        is QueryResultItemDocument.DeferredDetail -> QueryResultItemWireDocument.DeferredDetail(detail, rowId)
        is QueryResultItemDocument.ImpactWitness -> QueryResultItemWireDocument.ImpactWitness(item)
        is QueryResultItemDocument.ValuePath -> QueryResultItemWireDocument.ValuePath(path, rowId?.value)
        is QueryResultItemDocument.ExactSymbol -> toExactWire()
        is QueryResultItemDocument.Occurrence ->
            QueryResultItemWireDocument.Occurrence(
                QueryReferenceWireDocument.ExactSymbol(ref.token.value),
                relation.toWireDocument(),
                rowId?.value,
                (producer as? QueryOccurrenceProducerDocument.Seed)?.seed,
                (producer as? QueryOccurrenceProducerDocument.Unavailable)?.reason,
            )
        is QueryResultItemDocument.ReferenceOccurrence ->
            QueryResultItemWireDocument.ReferenceOccurrence(
                QueryReferenceWireDocument.ExactSymbol(ref.token.value),
                occurrence.toWireDocument(),
                rowId?.value,
            )
        is QueryResultItemDocument.TraversalRecord ->
            QueryResultItemWireDocument.TraversalRecord(
                QueryReferenceWireDocument.ExactSymbol(ref.token.value),
                record.toWireDocument(),
                rowId?.value,
            )
        is QueryResultItemDocument.BindingRow ->
            QueryResultItemWireDocument.BindingRow(left.toWire(), right.toWire(), rowId?.value)
    }

private fun QueryResultItemDocument.ExactSymbol.toExactWire(): QueryResultItemWireDocument.ExactSymbol =
    QueryResultItemWireDocument.ExactSymbol(
        ref = QueryReferenceWireDocument.ExactSymbol(ref.token.value),
        kind = kind.toWireDocument(),
        name = name?.value,
        location =
            location?.let { QueryExactLocationWireDocument(it.file.value, it.range.toWireDocument(), it.nameOffset) },
        signature = signature?.toWireDocument(),
        connections = connections.values.map(RelationFactDocument::toWireDocument),
        symbolId = symbolId.value,
        source =
            source?.let {
                QuerySourceWindowWireDocument(
                    it.text.value,
                    SourceLineRangeWireDocument(it.lines.startInclusive.value, it.lines.endInclusive.value),
                )
            },
        rowId = rowId?.value,
        matches = matches?.values?.map { it.toWireDocument() },
        facts = facts,
        key = key,
    )

private fun QueryBindingCellDocument.toWire(): QueryBindingCellWireDocument =
    when (this) {
        is QueryBindingCellDocument.Symbol -> QueryBindingCellWireDocument.Symbol(name, symbol.toExactWire())
        is QueryBindingCellDocument.Occurrence ->
            QueryBindingCellWireDocument.Occurrence(
                name,
                symbol.toExactWire(),
                relation.toWireDocument(),
            )
    }

internal fun QueryResultItemWireDocument.toContract(): WireDocumentConversion<QueryResultItemDocument> =
    when (this) {
        is QueryResultItemWireDocument.DeferredDetail ->
            WireDocumentConversion.Converted(QueryResultItemDocument.DeferredDetail(detail, rowId))
        is QueryResultItemWireDocument.ImpactWitness ->
            WireDocumentConversion.Converted(QueryResultItemDocument.ImpactWitness(item))
        is QueryResultItemWireDocument.ValuePath ->
            optionalRowId(rowId).mapConverted { QueryResultItemDocument.ValuePath(path, it) }
        is QueryResultItemWireDocument.ExactSymbol -> toExactContract()
        is QueryResultItemWireDocument.Occurrence ->
            ref.token.queryItemText().flatMapConverted { token ->
                relation.toContract().flatMapConverted { fact ->
                    optionalRowId(rowId).flatMapConverted { id ->
                        occurrenceProducer(producerSeed, producerSeedUnavailable).mapConverted { producer ->
                            QueryResultItemDocument.Occurrence(
                                QueryReferenceDocument.ExactSymbol(token),
                                fact,
                                id,
                                producer,
                            )
                        }
                    }
                }
            }
        is QueryResultItemWireDocument.ReferenceOccurrence ->
            ref.token.queryItemText().flatMapConverted { token ->
                occurrence.toContract().flatMapConverted { occurrence ->
                    optionalRowId(rowId).mapConverted { id ->
                        QueryResultItemDocument.ReferenceOccurrence(
                            QueryReferenceDocument.ExactSymbol(token),
                            occurrence,
                            id,
                        )
                    }
                }
            }
        is QueryResultItemWireDocument.TraversalRecord ->
            ref.token.queryItemText().flatMapConverted { token ->
                record.toContract().flatMapConverted { record ->
                    optionalRowId(rowId).mapConverted { id ->
                        QueryResultItemDocument.TraversalRecord(QueryReferenceDocument.ExactSymbol(token), record, id)
                    }
                }
            }
        is QueryResultItemWireDocument.BindingRow ->
            combineConverted(left.toContract(), right.toContract(), optionalRowId(rowId)) { first, second, id ->
                    QueryResultItemDocument.BindingRow.create(first, second, id)
                }
                .flatMapConverted { it.toWireDocumentConversion() }
    }

private fun QueryBindingCellWireDocument.toContract(): WireDocumentConversion<QueryBindingCellDocument> =
    when (this) {
        is QueryBindingCellWireDocument.Symbol ->
            symbol.toExactContract().mapConverted { QueryBindingCellDocument.Symbol(name, it) }
        is QueryBindingCellWireDocument.Occurrence ->
            combineConverted(symbol.toExactContract(), relation.toContract()) { symbol, fact ->
                QueryBindingCellDocument.Occurrence(name, symbol, fact)
            }
    }

private fun QueryResultItemWireDocument.ExactSymbol.toExactContract():
    WireDocumentConversion<QueryResultItemDocument.ExactSymbol> =
    ref.token.queryItemText().flatMapConverted { token ->
        optionalText(name).flatMapConverted { projectedName ->
            location.toContract().flatMapConverted { projectedLocation ->
                optionalSignature(signature).flatMapConverted { projectedSignature ->
                    connections.convertEach(RelationFactWireDocument::toContract).flatMapConverted { relations ->
                        relations.queryItemBounded().flatMapConverted { boundedFacts ->
                            source.toContract().flatMapConverted { projectedSource ->
                                optionalMatches(matches).flatMapConverted { projectedMatches ->
                                    optionalRowId(rowId).flatMapConverted { projectedRowId ->
                                        io.github.amichne.kast.protocol.contract.SymbolIdDocument.parse(symbolId)
                                            .toWireDocumentConversion()
                                            .flatMapConverted { identity ->
                                                if (!matchesBelongTo(projectedLocation, projectedMatches)) {
                                                    WireDocumentConversion.Rejected
                                                } else
                                                    WireDocumentConversion.Converted(
                                                        QueryResultItemDocument.ExactSymbol(
                                                            ref = QueryReferenceDocument.ExactSymbol(token),
                                                            kind = kind.toContract(),
                                                            name = projectedName,
                                                            location = projectedLocation,
                                                            signature = projectedSignature,
                                                            connections = boundedFacts,
                                                            symbolId = identity,
                                                            source = projectedSource,
                                                            rowId = projectedRowId,
                                                            matches = projectedMatches,
                                                            facts = facts,
                                                            key = key,
                                                        )
                                                    )
                                            }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

private fun matchesBelongTo(
    location: QueryExactLocationDocument?,
    matches: BoundedProtocolList<QueryTextMatchDocument>?,
): Boolean = location == null || matches?.values?.all { it.isWithin(location) } != false

private fun QueryTextMatchDocument.isWithin(location: QueryExactLocationDocument): Boolean =
    when (this) {
        is QueryTextMatchDocument.IndexedWord ->
            file == location.file &&
                range.startInclusive.value >= location.range.startInclusive.value &&
                range.endExclusive.value <= location.range.endExclusive.value
    }

private fun QueryExactLocationWireDocument?.toContract(): WireDocumentConversion<QueryExactLocationDocument?> =
    when {
        this == null -> WireDocumentConversion.Converted(null)
        nameOffset != null && nameOffset.value !in range.startInclusive until range.endExclusive ->
            WireDocumentConversion.Rejected
        else ->
            combineConverted(file.queryItemText(), range.toContract()) { file, range ->
                QueryExactLocationDocument(file, range, nameOffset)
            }
    }

private fun optionalText(value: String?): WireDocumentConversion<ProtocolText?> =
    value?.queryItemText()?.mapConverted { it } ?: WireDocumentConversion.Converted(null)

private fun optionalMatches(
    value: List<QueryTextMatchWireDocument>?
): WireDocumentConversion<BoundedProtocolList<io.github.amichne.kast.protocol.contract.QueryTextMatchDocument>?> =
    if (value == null) WireDocumentConversion.Converted(null)
    else value.convertEach(QueryTextMatchWireDocument::toContract).flatMapConverted { it.queryItemBounded() }

private fun optionalRowId(value: String?): WireDocumentConversion<QueryResultRowReference?> =
    value?.let { QueryResultRowReference.parse(it).toWireDocumentConversion() }
        ?: WireDocumentConversion.Converted(null)

private fun optionalSignature(
    value: CompilerSignatureWireDocument?
): WireDocumentConversion<CompilerSignatureDocument?> =
    value?.toContract()?.mapConverted { it } ?: WireDocumentConversion.Converted(null)

private fun String.queryItemText() = ProtocolText.parse(this).toWireDocumentConversion()

private fun <Value> List<Value>.queryItemBounded() = BoundedProtocolList.create(this).toWireDocumentConversion()

/** A row carries a seed or the reason it has none, never both. */
private fun occurrenceProducer(
    seed: io.github.amichne.kast.protocol.contract.QueryImpactProducerDocument?,
    unavailable: io.github.amichne.kast.protocol.contract.QueryProducerSeedUnavailableDocument?,
): WireDocumentConversion<QueryOccurrenceProducerDocument> =
    when {
        seed != null && unavailable != null -> WireDocumentConversion.Rejected
        seed != null -> WireDocumentConversion.Converted(QueryOccurrenceProducerDocument.Seed(seed))
        unavailable != null ->
            WireDocumentConversion.Converted(QueryOccurrenceProducerDocument.Unavailable(unavailable))
        else -> WireDocumentConversion.Converted(QueryOccurrenceProducerDocument.None)
    }

package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.QueryExactFailureDocument
import io.github.amichne.kast.protocol.contract.QueryItemFailureDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateFailureDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRefinementLocationDocument
import io.github.amichne.kast.protocol.contract.QuerySourceFailureDocument

internal fun QueryItemFailureDocument.toWire(): QueryItemFailureWireDocument =
    when (this) {
        is QueryItemFailureDocument.Refinement ->
            QueryItemFailureWireDocument.Refinement(
                QueryRefinementLocationWireDocument(location.file.value, location.offset.value),
                QueryExactFailureWireDocument.valueOf(reason.name),
            )
        is QueryItemFailureDocument.ExactReference ->
            QueryItemFailureWireDocument.ExactReference(
                ref.exactWire(),
                QueryExactFailureWireDocument.valueOf(reason.name),
            )
        is QueryItemFailureDocument.Predicate ->
            QueryItemFailureWireDocument.Predicate(
                ref.exactWire(),
                QueryPredicateFailureWireDocument.valueOf(reason.name),
            )
        is QueryItemFailureDocument.Source ->
            QueryItemFailureWireDocument.Source(
                ref.exactWire(),
                QuerySourceFailureWireDocument.valueOf(reason.name),
            )
        is QueryItemFailureDocument.Facts -> QueryItemFailureWireDocument.Facts(ref.exactWire(), reason)
        is QueryItemFailureDocument.SourceEnumerationIncomplete ->
            QueryItemFailureWireDocument.SourceEnumerationIncomplete(
                ref.exactWire(),
                qualification.toWireDocument(),
            )
        is QueryItemFailureDocument.Relation ->
            QueryItemFailureWireDocument.Relation(
                ref.exactWire(),
                relation.toWireDocument(),
                reason.toWireDocument(),
            )
        is QueryItemFailureDocument.Walk ->
            QueryItemFailureWireDocument.Walk(
                ref.exactWire(),
                relation.toWireDocument(),
                reason.toWireDocument(),
            )
    }

private fun QueryReferenceDocument.ExactSymbol.exactWire() = QueryReferenceWireDocument.ExactSymbol(token.value)

internal fun QueryItemFailureWireDocument.toContract(): WireDocumentConversion<QueryItemFailureDocument> =
    when (this) {
        is QueryItemFailureWireDocument.Refinement -> toRefinementContract()
        is QueryItemFailureWireDocument.ExactReference ->
            ref.token.queryProtocolText().mapConverted { token ->
                QueryItemFailureDocument.ExactReference(
                    QueryReferenceDocument.ExactSymbol(token),
                    QueryExactFailureDocument.valueOf(reason.name),
                )
            }
        is QueryItemFailureWireDocument.Predicate ->
            ref.token.queryProtocolText().mapConverted { token ->
                QueryItemFailureDocument.Predicate(
                    QueryReferenceDocument.ExactSymbol(token),
                    QueryPredicateFailureDocument.valueOf(reason.name),
                )
            }
        is QueryItemFailureWireDocument.Source ->
            ref.token.queryProtocolText().mapConverted { token ->
                QueryItemFailureDocument.Source(
                    QueryReferenceDocument.ExactSymbol(token),
                    QuerySourceFailureDocument.valueOf(reason.name),
                )
            }
        is QueryItemFailureWireDocument.Facts ->
            ref.token.queryProtocolText().mapConverted { token ->
                QueryItemFailureDocument.Facts(QueryReferenceDocument.ExactSymbol(token), reason)
            }
        is QueryItemFailureWireDocument.SourceEnumerationIncomplete -> toSourceEnumerationContract()
        is QueryItemFailureWireDocument.Relation ->
            ref.token.queryProtocolText().mapConverted { token ->
                QueryItemFailureDocument.Relation(
                    QueryReferenceDocument.ExactSymbol(token),
                    relation.toContract(),
                    reason.toContract(),
                )
            }
        is QueryItemFailureWireDocument.Walk ->
            ref.token.queryProtocolText().mapConverted { token ->
                QueryItemFailureDocument.Walk(
                    QueryReferenceDocument.ExactSymbol(token),
                    relation.toContract(),
                    reason.toContract(),
                )
            }
    }

private fun QueryItemFailureWireDocument.Refinement.toRefinementContract():
    WireDocumentConversion<QueryItemFailureDocument.Refinement> =
    location.file.queryProtocolText().flatMapConverted { file ->
        location.offset.protocolOffset().mapConverted { offset ->
            QueryItemFailureDocument.Refinement(
                QueryRefinementLocationDocument(file, offset),
                QueryExactFailureDocument.valueOf(reason.name),
            )
        }
    }

private fun QueryItemFailureWireDocument.SourceEnumerationIncomplete.toSourceEnumerationContract():
    WireDocumentConversion<QueryItemFailureDocument.SourceEnumerationIncomplete> =
    combineConverted(ref.token.queryProtocolText(), qualification.toContract()) { reference, progress ->
        QueryItemFailureDocument.SourceEnumerationIncomplete(QueryReferenceDocument.ExactSymbol(reference), progress)
    }

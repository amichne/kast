package io.github.amichne.kast.change.apply

import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationFact
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.RelationProvenance
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.CompilerSymbolKind
import io.github.amichne.kast.symbol.contract.SymbolSelector

/** The generated callers() function contains all non-declaration occurrences in the rename fixture. */
internal fun callerFacts(
    selector: SymbolSelector,
    request: RelationRequest,
    text: String,
    matches: List<MatchResult>,
): List<RelationFact> {
    if (matches.isEmpty()) return emptyList()
    val caller =
        CompilerGroundedSymbolEvidence.fromBoundary(
                file = selector.file,
                rawStartInclusive = text.indexOf("fun callers()"),
                rawEndExclusive = text.lastIndexOf('\n'),
                rawName = "callers",
                rawQualifiedIdentity = "sample.callers",
                kind = CompilerSymbolKind.FUNCTION,
                signature =
                    CanonicalCompilerSignature.function(
                            rawQualifiedIdentity = "sample.callers",
                            rawReceiverType = null,
                            rawContextReceiverTypes = emptyList(),
                            rawValueParameterTypes = emptyList(),
                            rawTypeParameterCount = 0,
                        )
                        .refined(),
            )
            .refined()
    val source = RelationEndpoint.resolve(selector.lease, selector.scope, caller).refined()
    return matches.map { match ->
        val occurrence =
            RelationOccurrence.fromBoundary(selector.file, match.range.first, match.range.last + 1).refined()
        RelationFact.create(
                request = request,
                source = source,
                target = request.subject,
                occurrence = occurrence,
                provenance = RelationProvenance.K2_AUTHORED_SOURCE,
            )
            .refined()
    }
}

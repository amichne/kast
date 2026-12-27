package io.github.amichne.kast.cli.rpc

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CompilerReceiverDocument
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.CompilerTypeParameterCountDocument
import io.github.amichne.kast.protocol.contract.QueryContainmentDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDirectoryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryExactLocationDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryProofModelDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.SourceRangeDocument
import io.github.amichne.kast.protocol.contract.SymbolIdDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument

/** Production-serialized replies of a file listing and a supers read, for the affected command. */
internal object AffectedReplyFixtures {
    /** `--all --in FILE --kind ... --fields name,location`. */
    private fun listing(file: String) =
        QueryQuestionDocument(
            QueryFromDocument.Symbols(
                QueryMatchDocument.All,
                QueryScopeDocument(
                    directory = QueryDirectoryScopeDocument(text(file), QueryContainmentDocument.DESCENDANTS),
                    packageName = null,
                ),
                BoundedProtocolList.create(QueryDeclarationKindDocument.entries).fixtureValue(),
            ),
            bounded(),
            symbols(QuerySymbolFieldDocument.NAME, QuerySymbolFieldDocument.LOCATION),
        )

    /** `--ref REF --relation supers --fields name,signature,location`, with a static completion. */
    private val supers =
        RecipeCallers.question.copy(
            steps = bounded(QueryStepDocument.Related(RelationKindDocument.SUPERS)),
            output =
                symbols(
                    QuerySymbolFieldDocument.NAME,
                    QuerySymbolFieldDocument.SIGNATURE,
                    QuerySymbolFieldDocument.LOCATION,
                ),
            proofModel = QueryProofModelDocument(),
        )

    private val references =
        RecipeCallers.question.copy(
            steps = bounded(),
            output = symbols(QuerySymbolFieldDocument.NAME, QuerySymbolFieldDocument.LOCATION),
            proofModel = QueryProofModelDocument(),
        )

    fun declaration(
        ref: String,
        kind: SymbolKindDocument,
        name: String?,
        file: String,
        start: Int,
        end: Int,
        signature: CompilerSignatureDocument? = null,
    ) =
        QueryResultItemDocument.ExactSymbol(
            ref = QueryReferenceDocument.ExactSymbol(text(ref)),
            kind = kind,
            name = name?.let(::text),
            location =
                QueryExactLocationDocument(
                    text(file),
                    SourceRangeDocument.create(offset(start), offset(end)).fixtureValue(),
                ),
            signature = signature,
            connections = bounded(),
            symbolId = SymbolIdDocument.parse("sym:" + ref.substringAfterLast(':').padEnd(43, 'A')).fixtureValue(),
        )

    fun function(identity: String) =
        CompilerSignatureDocument.Function(
            qualifiedIdentity = text(identity),
            receiver = CompilerReceiverDocument.Absent,
            contextReceivers = bounded(),
            valueParameters = bounded(),
            typeParameterCount = CompilerTypeParameterCountDocument.parse(0).fixtureValue(),
        )

    /** Every listed declaration of [file] on one complete page. */
    fun listed(file: String, vararg rows: QueryResultItemDocument): ToolRpcReply =
        RecipePageFixtures.complete(retained(listing(file), rows.toList()).firstRows(rows.size))

    /** Proven rows of an incomplete listing, as a retained read presents them. */
    fun qualified(file: String, vararg rows: QueryResultItemDocument): ToolRpcReply =
        RecipePageFixtures.incomplete(retained(listing(file), rows.toList()).firstRows(rows.size))

    /** A listing whose completion is unproven; its rows are retained as [recipeResult]. */
    val unproven: ToolRpcReply = RecipePageFixtures.rejected(RecipeCallers.rejection(recipeResult))

    fun executionRejected(reason: QueryExecutionRejectionDocument): ToolRpcReply =
        RecipePageFixtures.rejected(QueryRunRejection.ExecutionRejected(reason))

    /** `--ref REF... --fields name,location --retain`: the changed declarations, retained as [recipeResult]. */
    fun changedSet(vararg rows: QueryResultItemDocument): ToolRpcReply =
        RecipePageFixtures.complete(retained(references, rows.toList()).firstRows(rows.size))

    /** Every member the declaration overrides on one complete page. */
    fun overridden(vararg rows: QueryResultItemDocument): ToolRpcReply =
        RecipePageFixtures.complete(retained(supers, rows.toList()).firstRows(rows.size))

    /** Members of a supers list whose coverage is incomplete. */
    fun overriddenIncomplete(vararg rows: QueryResultItemDocument): ToolRpcReply =
        RecipePageFixtures.incomplete(retained(supers, rows.toList()).firstRows(rows.size))
}

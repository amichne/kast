package io.github.amichne.kast.cli.rpc

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.LiveReadOutputSchemaTest
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.CompilerSymbolEvidenceDocument
import io.github.amichne.kast.protocol.contract.ProtocolSourceText
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryProofModelDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRelationCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.RelationFactCoverageDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationOccurrenceDocument
import io.github.amichne.kast.protocol.contract.RelationOwnershipUnavailableCauseDocument
import io.github.amichne.kast.protocol.contract.RelationProvenanceDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceOccurrenceDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceOwnershipDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceUsageDocument
import io.github.amichne.kast.protocol.contract.SourceLineRangeDocument
import io.github.amichne.kast.protocol.contract.SourceRangeDocument
import io.github.amichne.kast.protocol.contract.SourceTextProjectionDocument
import io.github.amichne.kast.protocol.contract.SymbolDocument
import io.github.amichne.kast.protocol.contract.SymbolKindDocument
import io.github.amichne.kast.protocol.contract.SymbolQualifiedIdentityDocument
import io.github.amichne.kast.protocol.contract.presentationPrefix
import io.github.amichne.kast.protocol.contract.presentationSuffix
import io.github.amichne.kast.protocol.wire.presentation.CanonicalSourceReadCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome

/** Production-serialized replies of a references query and of a source read, for the sites command. */
internal object SitesReplyFixtures {
    private val target =
        SymbolDocument.create(
                selector = text("exact:v5:T"),
                kind = SymbolKindDocument.CLASSLIKE,
                name = text("Target"),
                qualifiedIdentity = SymbolQualifiedIdentityDocument.Available(text("demo.Target")),
                file = text("Target.kt"),
                range = SourceRangeDocument.create(offset(0), offset(12)).fixtureValue(),
                compilerEvidence =
                    CompilerSymbolEvidenceDocument.fromSignature(
                            io.github.amichne.kast.protocol.contract.CompilerSignatureDocument.ClassLike(
                                text("demo.Target")
                            )
                        )
                        .fixtureValue(),
            )
            .fixtureValue()

    /** `--ref exact:v5:T --relation references --output occurrences`, with a static completion. */
    val question =
        RecipeCallers.question.copy(
            steps = bounded(QueryStepDocument.Related(RelationKindDocument.REFERENCES)),
            output = QueryOutputDocument.Occurrences,
            proofModel = QueryProofModelDocument(),
        )

    fun reference(
        file: String,
        start: Int,
        context: RelationReferenceContextDocument = RelationReferenceContextDocument.CODE,
        candidate: String = "candidate:v5:$start",
        usage: RelationReferenceUsageDocument = RelationReferenceUsageDocument.MENTION,
    ) =
        QueryResultItemDocument.ReferenceOccurrence(
            QueryReferenceDocument.ExactSymbol(target.selector),
            RelationReferenceOccurrenceDocument(
                target = target,
                meaning = RelationKindDocument.REFERENCES,
                occurrence =
                    RelationOccurrenceDocument(
                        text(candidate),
                        text(file),
                        SourceRangeDocument.create(offset(start), offset(start + 6)).fixtureValue(),
                    ),
                context = context,
                usage = usage,
                ownership =
                    RelationReferenceOwnershipDocument.Unavailable(
                        RelationOwnershipUnavailableCauseDocument.UNRESOLVED_DECLARATION
                    ),
                provenance = RelationProvenanceDocument.K2_AUTHORED_SOURCE,
                coverage = RelationFactCoverageDocument.EXACT_COMPILER_CONFIRMED,
            ),
        )

    /** Every row on one page. */
    fun page(vararg rows: QueryResultItemDocument): ToolRpcReply =
        RecipePageFixtures.complete(retained(question, rows.toList()).firstPageOf(rows.size))

    /** The rows retained as one result, presented as a first page of one row and a last page of the rest. */
    fun pages(vararg rows: QueryResultItemDocument): Pair<ToolRpcReply, ToolRpcReply> {
        val result = retained(question, rows.toList())
        return RecipePageFixtures.complete(result.firstPage()) to RecipePageFixtures.complete(result.lastPage())
    }

    /** Rows retained with one relation observation, which a first page can leave for later evidence pages. */
    fun withEvidence(rows: List<QueryResultItemDocument>): QueryRunResult =
        retained(question, rows, observations = callerEvidence(QueryRelationCoverageDocument.Exhausted))

    /** The confirmed rows of a run that accepts a partial answer and whose completion is unproven. */
    fun partialAnswer(vararg rows: QueryResultItemDocument): ToolRpcReply =
        RecipePageFixtures.partialAnswer(retained(question, rows.toList()).firstPageOf(rows.size))

    fun qualified(row: QueryResultItemDocument): ToolRpcReply =
        RecipePageFixtures.incomplete(
            retained(question, listOf(row), observations = callerEvidence(incompleteCallers)).firstPage()
        )

    /** A complete `source read` whose text starts on [line]. */
    fun source(line: Long): ToolRpcReply {
        val schemas = LiveReadOutputSchemaTest()
        val basis = EvidenceBasis.Published(readTestGeneration(7).fixtureValue())
        val result = schemas.sourceResult(basis)
        val returned =
            result.copy(
                text =
                    SourceTextProjectionDocument.Returned(
                        result.region.selection,
                        ProtocolSourceText.parse("").fixtureValue(),
                        SourceLineRangeDocument.parse(line, line).fixtureValue(),
                    )
            )
        val exit =
            when (
                val projection =
                    CanonicalSourceReadCliDocuments.project(
                        OperationOutcome.Complete(EvidenceEnvelope(CanonicalOperation.SOURCE_READ.id, basis, returned))
                    )
            ) {
                is ProjectedOperationOutcome.Complete -> CliExit.Complete(projection.document)
                is ProjectedOperationOutcome.Qualified -> CliExit.Qualified(projection.document)
                is ProjectedOperationOutcome.Rejected -> CliExit.OperationRejected(projection.document)
            }
        return presentToolRpcExit(exit) { document ->
            schemas.assertAdmits(CanonicalOperation.SOURCE_READ, document)
            true
        }
    }
}

private fun QueryRunResult.firstPageOf(rows: Int): QueryRunResult = presentationPrefix(rows).fixtureValue()

/** The page of the first [rows] rows. */
internal fun QueryRunResult.firstRows(rows: Int): QueryRunResult = presentationPrefix(rows).fixtureValue()

/** The page that starts after [rows] rows; after every row it holds only evidence. */
internal fun QueryRunResult.lastRows(rows: Int): QueryRunResult = presentationSuffix(rows).fixtureValue()

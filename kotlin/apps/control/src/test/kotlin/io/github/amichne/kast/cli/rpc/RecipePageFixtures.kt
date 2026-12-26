package io.github.amichne.kast.cli.rpc

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.LiveReadOutputSchemaTest
import io.github.amichne.kast.cli.direct.managedWorkspaceRejected
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.distribution.contract.ContainerFailure
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.QueryCheckpointDocument
import io.github.amichne.kast.protocol.contract.QueryEvidenceCursor
import io.github.amichne.kast.protocol.contract.QueryExecutionContinuation
import io.github.amichne.kast.protocol.contract.QueryInvocationDocument
import io.github.amichne.kast.protocol.contract.QueryInvocationStop
import io.github.amichne.kast.protocol.contract.QueryKnownMinimum
import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryPreparedCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryPreviewDocument
import io.github.amichne.kast.protocol.contract.QueryProofModelDocument
import io.github.amichne.kast.protocol.contract.QueryQualifiedProgressDocument
import io.github.amichne.kast.protocol.contract.QueryRelationCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import io.github.amichne.kast.protocol.contract.QueryResultInterpretationDocument
import io.github.amichne.kast.protocol.contract.QueryRunFailure
import io.github.amichne.kast.protocol.contract.QueryRunQualification
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QuerySymbolFieldDocument
import io.github.amichne.kast.protocol.contract.QueryTerminalReasonDocument
import io.github.amichne.kast.protocol.contract.ReadResumeActionDocument
import io.github.amichne.kast.protocol.contract.admittedPresentationWindow
import io.github.amichne.kast.protocol.contract.presentationSuffix
import io.github.amichne.kast.protocol.wire.presentation.AgentInterfaceDiscoveryFixture
import io.github.amichne.kast.protocol.wire.presentation.CanonicalQueryCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import io.github.amichne.kast.protocol.wire.presentation.QueryCompletionPublicReadQuery
import io.github.amichne.kast.protocol.wire.presentation.QueryCompletionPublicReadRequest
import io.github.amichne.kast.protocol.wire.presentation.toCompletionPublicOutput
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** The Python recipe replays these public CLI replies. Only the explicit generator writes to stdout. */
internal object RecipePageFixtures {
    private val json = Json { prettyPrint = true }
    private val schemas = LiveReadOutputSchemaTest()
    private val fields = symbols(QuerySymbolFieldDocument.NAME, QuerySymbolFieldDocument.LOCATION)
    private val emptyFields = symbols()

    @JvmStatic
    fun main(args: Array<String>) {
        println(if (args.firstOrNull() == "requests") requests() else serialized())
    }

    fun serialized(): String =
        json.encodeToString(MapSerializer(String.serializer(), ToolRpcReply.serializer()), cases())

    fun requests(): String {
        fun read(
            output: QueryOutputDocument,
            cursor: QueryResultCursor = QueryResultCursor.Start,
            evidence: QueryEvidenceCursor? = null,
        ) =
            QueryCompletionPublicReadQuery(
                QueryCompletionPublicReadRequest.rows(
                    result = recipeResult,
                    output = output.toCompletionPublicOutput(),
                    cursor = cursor,
                    evidenceCursor = evidence,
                )
            )
        val queries =
            linkedMapOf(
                "occurrences" to read(QueryOutputDocument.Occurrences),
                "fields" to read(fields),
                "emptyFields" to read(emptyFields),
                "traversal" to read(QueryOutputDocument.TraversalRecords),
                "rowSuffix" to read(fields, cursor = QueryResultCursor.parse(1).fixtureValue()),
                "evidenceSuffix" to read(fields, evidence = QueryEvidenceCursor.parse(1).fixtureValue()),
            )
        return json.encodeToString(
            MapSerializer(String.serializer(), QueryCompletionPublicReadQuery.serializer()),
            queries,
        )
    }

    private fun cases(): Map<String, ToolRpcReply> = buildMap {
        with(RecipeCallers) {
            val symbols = retained(question, listOf(directRow, runRow))
            put("symbolsFirst", complete(symbols.firstPage()))
            put("symbolsLast", complete(symbols.lastPage()))
            put("chain", complete(retained(chain, listOf(outer(overloaded = false)))))
            put("overloads", complete(retained(chain, listOf(outer(overloaded = true)))))
            put("invoker", complete(retained(question, listOf(invokerRow))))
            put("proofs", complete(retained(proofs, proofRows)))
            put("rejected", project(OperationOutcome.Rejected(rejection(recipeResult))))
            put("boundaryRejected", boundaryRejection())
            put("inputRejected", ToolRpcReply.Rejected(ToolRpcFailure.INVALID_ARGUMENTS))
            put("emptyEffectSet", complete(retained(emptyEffectSet, emptyList())))
            put("static", complete(retained(question.copy(proofModel = QueryProofModelDocument()), emptyList())))
        }
        addRetainedReads()
        addDeferredPages()
        with(RecipeWidget) {
            put("widget", complete(retained(declarations, listOf(widget))))
            val pages = retained(constructors, constructorRows)
            put("constructorsFirst", complete(pages.firstPage()))
            put("constructorsLast", complete(pages.lastPage()))
        }
    }

    private fun MutableMap<String, ToolRpcReply>.addRetainedReads() {
        val occurrences = retained(RecipeCallers.occurrences, RecipeCallers.occurrenceRows)
        put("occurrencesFirst", complete(occurrences.firstPage()))
        put("occurrencesLast", complete(occurrences.lastPage()))
        put("deliveryFirst", delivery(occurrences.firstPage()))
        put("deliveryLast", delivery(occurrences.lastPage()))
        put("timeoutFirst", timeout(occurrences.firstPage()))
        put("timeoutLast", timeout(occurrences.lastPage()))
        val original = RecipeCallers.named.copy(proofModel = RecipeCallers.emptyEffectSet.proofModel)
        val rows = listOf(RecipeCallers.fields("first"), RecipeCallers.fields("second"))
        val selected = retained(original, rows, fields)
        put("fieldsFirst", complete(selected.firstPage()))
        put("fieldsLast", complete(selected.lastPage()))
        put("rowSuffix", complete(selected.lastPage()))
        val observed =
            retained(
                question = original,
                rows = rows,
                output = fields,
                observations = callerEvidence(QueryRelationCoverageDocument.Exhausted),
            )
        put("evidenceSuffix", complete(observed.afterFirstObservation()))
        val identities = retained(original, rows.map { it.copy(name = null, location = null) }, emptyFields)
        put("emptyFieldsFirst", complete(identities.firstPage()))
        put("emptyFieldsLast", complete(identities.lastPage()))
        val traversal = retained(RecipeCallers.walk, RecipeCallers.traversalRows, QueryOutputDocument.TraversalRecords)
        put("traversalFirst", complete(traversal.firstPage()))
    }

    private fun MutableMap<String, ToolRpcReply>.addDeferredPages() {
        val occurrence =
            retained(
                RecipeCallers.occurrences,
                listOf(RecipeCallers.occurrenceRows.last()),
                observations = callerEvidence(incompleteCallers),
            )
        put("qualifiedOccurrence", incomplete(occurrence.firstPage()))
        put("qualifiedEvidence", incomplete(occurrence.lastPage().deferObservation()))
        val first = retained(RecipeCallers.question, listOf(deferredRow(0), RecipeCallers.caller))
        put("deferredFirst", complete(first.firstPage()))
        put("callerLast", complete(first.lastPage()))
        val last =
            retained(
                RecipeCallers.question,
                listOf(RecipeCallers.caller, deferredRow(1)),
                observations = callerEvidence(QueryRelationCoverageDocument.Exhausted),
            )
        put("callerFirst", complete(last.firstPage()))
        put("deferredLast", complete(last.lastPage().firstPage()))
        put("evidenceFinal", complete(last.presentationSuffix(2).fixtureValue()))
    }

    fun complete(page: QueryRunResult) = project(OperationOutcome.Complete(envelope(page)))

    /** A rejected query, as the public shell receives its document. */
    fun rejected(failure: QueryRunFailure) = project(OperationOutcome.Rejected(failure))

    private fun delivery(page: QueryRunResult) =
        qualified(
            page,
            QueryLimitationDocument.BYTE_LIMIT_REACHED,
            QueryQualifiedProgressDocument.Resumable(
                QueryCheckpointDocument.RetainedOutput(
                    QueryExecutionContinuation.Output.parse("query-output:v1:00000000-0000-0000-0000-000000000002")
                        .fixtureValue(),
                    QueryPreparedCoverageDocument.Complete,
                ),
                ReadResumeActionDocument.INCREASE_EXECUTION_BUDGET,
            ),
        )

    private fun timeout(page: QueryRunResult): ToolRpcReply {
        val items = page.items.values
        val preview = QueryPreviewDocument.Prefix(items.size, CanonicalQueryCliDocuments.previewBytes(items))
        val invocation =
            QueryInvocationDocument.create(
                    checkNotNull(page.presentationWindow).resultEnd.value,
                    preview,
                    QueryInvocationStop.TIME_LIMIT_REACHED,
                )
                .fixtureValue()
        return qualified(
            page.copy(invocation = invocation),
            QueryLimitationDocument.TIME_LIMIT_REACHED,
            QueryQualifiedProgressDocument.TerminalIncomplete(QueryTerminalReasonDocument.UPSTREAM_INCOMPLETE),
        )
    }

    /**
     * A run that accepts a partial answer and whose completion Kast did not prove: its confirmed rows on one partial
     * page that names the unproven cause, as the server returns it in place of a rejection.
     */
    fun partialAnswer(page: QueryRunResult): ToolRpcReply {
        val unproven = RecipeCallers.rejection(recipeResult)
        val interpretation =
            QueryResultInterpretationDocument.EvidenceOnly(unproven.model, unproven.cause, unproven.originalCoverage)
        return qualified(
            page.copy(interpretation = interpretation),
            QueryLimitationDocument.STATIC_MODEL_UNPROVEN,
            QueryQualifiedProgressDocument.TerminalIncomplete(QueryTerminalReasonDocument.UPSTREAM_INCOMPLETE),
        )
    }

    fun incomplete(page: QueryRunResult) =
        qualified(
            page,
            QueryLimitationDocument.RELATION_INCOMPLETE,
            QueryQualifiedProgressDocument.TerminalIncomplete(QueryTerminalReasonDocument.UPSTREAM_INCOMPLETE),
        )

    private fun qualified(
        page: QueryRunResult,
        limitation: QueryLimitationDocument,
        progress: QueryQualifiedProgressDocument,
    ): ToolRpcReply {
        val minimum = QueryKnownMinimum.parse(checkNotNull(page.presentationWindow).resultEnd.value).fixtureValue()
        val qualification = QueryRunQualification.create(minimum, listOf(limitation), progress).fixtureValue()
        return project(OperationOutcome.Qualified(envelope(page), qualification))
    }

    private fun envelope(page: QueryRunResult): EvidenceEnvelope<QueryRunResult> {
        val _ = page.admittedPresentationWindow().fixtureValue()
        return EvidenceEnvelope(CanonicalOperation.QUERY_RUN.id, AgentInterfaceDiscoveryFixture.basis(), page)
    }

    /** A workspace that cannot be prepared rejects before any query, at the managed workspace boundary. */
    private fun boundaryRejection(): ToolRpcReply =
        presentToolRpcExit(
            managedWorkspaceRejected(DaemonOperationFailure.ManagedWorkspace(ContainerFailure.INVALID_GRADLE_HOME))
        ) {
            error("A boundary rejection has no semantic schema")
        }

    private fun project(
        outcome: OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunFailure>
    ): ToolRpcReply {
        val exit =
            when (val projection = CanonicalQueryCliDocuments.project(outcome)) {
                is ProjectedOperationOutcome.Complete -> CliExit.Complete(projection.document)
                is ProjectedOperationOutcome.Qualified -> CliExit.Qualified(projection.document)
                is ProjectedOperationOutcome.Rejected -> CliExit.OperationRejected(projection.document)
            }
        val reply =
            presentToolRpcExit(exit) { document ->
                schemas.assertAdmits(CanonicalOperation.QUERY_RUN, document)
                true
            }
        check(reply !is ToolRpcReply.Rejected) { "Fixture failed CLI admission: $reply" }
        return reply
    }
}

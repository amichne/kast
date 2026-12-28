package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.protocol.contract.QueryEvidenceCursor
import io.github.amichne.kast.protocol.contract.QueryEvidenceWindowDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryKnownMinimum
import io.github.amichne.kast.protocol.contract.QueryLimitationDocument
import io.github.amichne.kast.protocol.contract.QueryOriginalEvidenceSummaryDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.QueryResultRowReference
import io.github.amichne.kast.protocol.contract.QueryRetainedPresentationWindow
import io.github.amichne.kast.protocol.contract.QueryRunQualification
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryUnimportedSourceRootsDocument
import io.github.amichne.kast.protocol.contract.QueryUnimportedSourceRootsFailure
import io.github.amichne.kast.query.contract.QueryContinuationState
import io.github.amichne.kast.query.contract.QueryCoverage
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots

/** Projects semantic rows and retained presentations through one canonical query outcome. */
internal class QueryOutcomeProjection(
    private val authority: QueryReferenceAuthority,
    private val state: QueryStateStore,
) {

    fun projectExecution(
        request: QueryRunRequest.Run,
        lease: SemanticReadAuthority,
        result: QueryExecutionResult,
        publicationOwner: QueryExecutionClaim? = null,
    ): OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunRejection> =
        when (result) {
            is QueryExecutionResult.ImpactRejected ->
                OperationOutcome.Rejected(QueryRunRejection.ImpactExecutionRejected(result.failure.executionDocument()))
            is QueryExecutionResult.Complete ->
                project(
                    request = request,
                    lease = lease,
                    result = result.result,
                    coverage = null,
                    continuationState = null,
                    publicationOwner = publicationOwner,
                    presentationOrigin = result.coverage.resultCount.value,
                )
            is QueryExecutionResult.Qualified ->
                project(
                    request = request,
                    lease = lease,
                    result = result.result,
                    coverage = result.coverage,
                    continuationState = result.continuation,
                    publicationOwner = publicationOwner,
                    presentationOrigin = result.coverage.knownMinimum.value,
                )
            is QueryExecutionResult.Rejected ->
                OperationOutcome.Rejected(
                    QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.valueOf(result.reason.name))
                )
            is QueryExecutionResult.SourceRootsNotImported ->
                when (val roots = result.roots.document()) {
                    is Refinement.Refined ->
                        OperationOutcome.Rejected(
                            QueryRunRejection.ExecutionRejected.sourceRootsNotImported(roots.value)
                        )
                    is Refinement.Rejected ->
                        OperationOutcome.Rejected(
                            QueryRunRejection.ExecutionRejected(
                                QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION
                            )
                        )
                }
        }

    fun readRetained(
        request: QueryRunRequest.ReadResult,
        lease: SemanticReadAuthority,
        publicationOwner: QueryExecutionClaim,
        maximumResults: ResultLimit,
    ): OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunRejection> {
        val restored =
            when (val value = state.restoreResult(request.result, lease, publicationOwner)) {
                is QueryResultRestoration.Restored -> value
                QueryResultRestoration.Unavailable ->
                    return rejected(QueryExecutionRejectionDocument.RESULT_UNAVAILABLE)
                QueryResultRestoration.StaleBasis -> return rejected(QueryExecutionRejectionDocument.RESULT_STALE_BASIS)
            }
        val selected =
            when (val admitted = prepareRetainedRead(request, restored, maximumResults)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return rejected(admitted.failure)
            }
        val outcome = projectRetainedRead(lease, restored, selected)
        val completed =
            completionEvidenceRead(
                withEvidenceWindow(outcome, selected.evidence.window),
                restored.request,
                restored.result,
                state,
            )
        return withRetainedReadMetadata(completed, request.detail, selected.originalSummary)
    }

    private data class RetainedReadSelection(
        val request: QueryRunRequest.ReadResult,
        val presentation: RetainedQueryPresentation,
        val evidence: QueryEvidencePresentation,
        val originalSummary: QueryOriginalEvidenceSummaryDocument,
    )

    private fun prepareRetainedRead(
        request: QueryRunRequest.ReadResult,
        restored: QueryResultRestoration.Restored,
        maximumResults: ResultLimit,
    ): Refinement<RetainedReadSelection, QueryExecutionRejectionDocument> {
        val detail = request.detail
        if (detail != null && detail.result != request.result)
            return Refinement.Rejected(QueryExecutionRejectionDocument.RESULT_UNAVAILABLE)
        val selectedRequest =
            when (val admitted = RetainedQueryPresentation.detailPresentation(restored, request)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return admitted
            }
        val selectedMaximum = if (detail == null) maximumResults else (ResultLimit.parse(1) as Refinement.Refined).value
        val presentation =
            when (val admitted = RetainedQueryPresentation.create(restored, selectedRequest, selectedMaximum)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return admitted
            }
        val summary = presentation.result.originalEvidenceSummary(restored.request)
        val evidence =
            when (val admitted = retainedEvidence(selectedRequest, presentation.result, selectedMaximum)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return admitted
            }
        return Refinement.Refined(RetainedReadSelection(selectedRequest, presentation, evidence, summary))
    }

    private fun projectRetainedRead(
        lease: SemanticReadAuthority,
        restored: QueryResultRestoration.Restored,
        selected: RetainedReadSelection,
    ): QueryPublishedPage =
        project(
            request = restored.request,
            lease = lease,
            result = selected.evidence.result,
            coverage = selected.presentation.coverage,
            continuationState = selected.presentation.producerProgress,
            output = selected.request.output,
            presentedRetention = QueryResultRetention.Retained(selected.request.result),
            presentedRowIds = selected.presentation.rowIds,
            originalPathRowIds = selected.presentation.originalPathRowIds,
            protectedResult = selected.request.result,
            presentationWindow = selected.presentation.window,
            progressOrigin = QueryProgressOrigin.RETAINED_RESULT,
            question =
                QueryQuestionDocument.from(restored.request).withCallbackEvidence(restored.result.callbackEvidence()),
            presentationOrigin =
                when (val original = restored.result.coverage) {
                    is QueryCoverage.Complete -> original.resultCount.value
                    is QueryCoverage.Qualified -> original.knownMinimum.value
                },
        )

    private fun retainedEvidence(
        request: QueryRunRequest.ReadResult,
        result: QueryResult,
        maximumResults: ResultLimit,
    ): Refinement<QueryEvidencePresentation, QueryExecutionRejectionDocument> =
        QueryEvidencePresentation.create(
            result,
            request.evidenceCursor ?: QueryEvidenceCursor.Start,
            maximumResults,
        )

    private fun withEvidenceWindow(
        outcome: QueryPublishedPage,
        window: QueryEvidenceWindowDocument,
    ): QueryPublishedPage =
        when (outcome) {
            is OperationOutcome.Complete ->
                outcome.copy(
                    evidence = outcome.evidence.copy(payload = outcome.evidence.payload.copy(evidenceWindow = window))
                )
            is OperationOutcome.Qualified ->
                outcome.copy(
                    evidence = outcome.evidence.copy(payload = outcome.evidence.payload.copy(evidenceWindow = window))
                )
            is OperationOutcome.Rejected -> outcome
        }

    private fun project(
        request: QueryRunRequest.Run,
        lease: SemanticReadAuthority,
        result: QueryResult,
        coverage: QueryCoverage.Qualified?,
        continuationState: QueryContinuationState?,
        output: QueryOutputDocument = request.output,
        presentedRetention: QueryResultRetention = QueryResultRetention.NotRequested,
        presentedRowIds: List<QueryResultRowReference>? = null,
        originalPathRowIds: List<QueryResultRowReference>? = null,
        protectedResult: QueryResultReference? = null,
        presentationWindow: QueryRetainedPresentationWindow? = null,
        progressOrigin: QueryProgressOrigin = QueryProgressOrigin.EXECUTION,
        presentationOrigin: Int? = null,
        publicationOwner: QueryExecutionClaim? = null,
        question: QueryQuestionDocument = QueryQuestionDocument.from(request),
    ): OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunRejection> {
        val evidence =
            when (val projected = projectEvidence(result, output, presentedRowIds, originalPathRowIds)) {
                is Refinement.Refined -> projected.value
                is Refinement.Rejected -> return OperationOutcome.Rejected(projected.failure)
            }
        val qualification =
            when (
                val projected =
                    projectQualification(
                        request,
                        coverage,
                        continuationState,
                        protectedResult,
                        progressOrigin,
                        publicationOwner,
                    )
            ) {
                is Refinement.Refined -> projected.value
                is Refinement.Rejected -> return contractRejected()
            }
        val presented =
            when (
                val projected =
                    QueryResultPresentation.present(
                        evidence.items,
                        presentedRetention,
                        presentedRowIds,
                    )
            ) {
                is Refinement.Refined -> projected.value
                is Refinement.Rejected -> return OperationOutcome.Rejected(projected.failure)
            }
        return finishProjection(
            lease = lease,
            question = question,
            evidence = evidence,
            presented = presented,
            qualification = qualification,
            window = presentationWindow,
            origin = presentationOrigin,
            output = output,
        )
    }

    private fun projectEvidence(
        result: QueryResult,
        output: QueryOutputDocument,
        rowIds: List<QueryResultRowReference>?,
        originalPathRowIds: List<QueryResultRowReference>?,
    ) = QueryProjectedEvidence.from(result, output, authority, rowIds, originalPathRowIds)

    private fun finishProjection(
        lease: SemanticReadAuthority,
        question: io.github.amichne.kast.protocol.contract.QueryQuestionDocument,
        evidence: QueryProjectedEvidence,
        presented: PresentedQueryRows,
        qualification: QueryRunQualification?,
        window: QueryRetainedPresentationWindow?,
        origin: Int?,
        output: QueryOutputDocument,
    ): OperationOutcome<QueryRunResult, QueryRunQualification, QueryRunRejection> {
        val minimum = origin?.let {
            QueryKnownMinimum.parse(it).refinedForQueryOrNull() ?: return contractRejected()
        }
        val fittedWindow =
            when (
                val admitted =
                    presented.retention.presentationWindow(
                        window,
                        presented.items.values.size,
                    )
            ) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return contractRejected()
            }
        val envelope =
            authority.resultEnvelope(
                lease,
                question,
                presented,
                evidence,
                fittedWindow,
                minimum,
                output,
            )
        return if (qualification == null) OperationOutcome.Complete(envelope)
        else OperationOutcome.Qualified(envelope, qualification)
    }

    private fun projectQualification(
        request: QueryRunRequest.Run,
        coverage: QueryCoverage.Qualified?,
        continuationState: QueryContinuationState?,
        protectedResult: QueryResultReference?,
        origin: QueryProgressOrigin,
        publicationOwner: QueryExecutionClaim?,
    ): Refinement<QueryRunQualification?, QueryExecutionRejectionDocument> {
        if (coverage == null && continuationState == null) return Refinement.Refined(null)
        val provenCoverage =
            coverage ?: return Refinement.Rejected(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION)
        val state =
            continuationState ?: return Refinement.Rejected(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION)
        val minimum =
            QueryKnownMinimum.parse(provenCoverage.knownMinimum.value).refinedForQueryOrNull()
                ?: return Refinement.Rejected(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION)
        val progress = projectQueryProgress(request, state, this.state, protectedResult, origin, publicationOwner)
        return when (
            val result =
                QueryRunQualification.create(
                    minimum,
                    provenCoverage.limitations.map { QueryLimitationDocument.valueOf(it.name) },
                    progress,
                )
        ) {
            is Refinement.Refined -> Refinement.Refined(result.value)
            is Refinement.Rejected -> Refinement.Rejected(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION)
        }
    }

    private fun contractRejected(): OperationOutcome.Rejected<QueryRunRejection> =
        OperationOutcome.Rejected(
            QueryRunRejection.ExecutionRejected(QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION)
        )

    private fun rejected(reason: QueryExecutionRejectionDocument): OperationOutcome.Rejected<QueryRunRejection> =
        OperationOutcome.Rejected(QueryRunRejection.ExecutionRejected(reason))
}

/** The model proved each root lies below its workspace, so only an unadmitted spelling can fail here. */
private fun UnimportedSourceRoots.document():
    Refinement<QueryUnimportedSourceRootsDocument, QueryUnimportedSourceRootsFailure> =
    QueryUnimportedSourceRootsDocument.of(workspaceRoot.value, roots.map { it.workspaceRelativeRoot.value })

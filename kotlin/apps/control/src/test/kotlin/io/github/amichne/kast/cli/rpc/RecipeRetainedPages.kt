package io.github.amichne.kast.cli.rpc

import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument
import io.github.amichne.kast.protocol.contract.QueryCallableReferences
import io.github.amichne.kast.protocol.contract.QueryDeferredDetailDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourceSetsDocument
import io.github.amichne.kast.protocol.contract.QueryEntryDetailSection
import io.github.amichne.kast.protocol.contract.QueryEntryDetailSelectorDocument
import io.github.amichne.kast.protocol.contract.QueryEntryDetailTarget
import io.github.amichne.kast.protocol.contract.QueryEvidenceCursor
import io.github.amichne.kast.protocol.contract.QueryEvidenceSummaryState
import io.github.amichne.kast.protocol.contract.QueryEvidenceWindowDocument
import io.github.amichne.kast.protocol.contract.QueryItemFailureDocument
import io.github.amichne.kast.protocol.contract.QueryOmissionSampleDocument
import io.github.amichne.kast.protocol.contract.QueryOmissionSamplesDocument
import io.github.amichne.kast.protocol.contract.QueryOriginalEvidenceSummaryDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryQuestionDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRelationCoverageDocument
import io.github.amichne.kast.protocol.contract.QueryRelationDomainDocument
import io.github.amichne.kast.protocol.contract.QueryRelationDomainFingerprint
import io.github.amichne.kast.protocol.contract.QueryRelationLimitationsDocument
import io.github.amichne.kast.protocol.contract.QueryRelationObservationDocument
import io.github.amichne.kast.protocol.contract.QueryRelationRequestedDomainDocument
import io.github.amichne.kast.protocol.contract.QueryResultCursor
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryResultReference
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import io.github.amichne.kast.protocol.contract.QueryRetainedPresentationWindow
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QuerySemanticScopeDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationLimitationDocument
import io.github.amichne.kast.protocol.contract.RelationProviderDocument
import io.github.amichne.kast.protocol.contract.presentationPrefix
import io.github.amichne.kast.protocol.contract.presentationSuffix
import io.github.amichne.kast.protocol.wire.QueryEntryDetailSerialization

internal val recipeResult = QueryResultReference.parse("result:v1:0d6e2c5a-7b3f-4c1d-9e8a-6f5b4a3c2d1e").fixtureValue()

/** Capture the original counts and authority before cutting the row and evidence pages. */
internal fun retained(
    question: QueryQuestionDocument,
    rows: List<QueryResultItemDocument>,
    output: QueryOutputDocument = question.output,
    observations: BoundedProtocolList<QueryRelationObservationDocument> = QueryRelationObservationDocument.Empty,
    failures: List<QueryItemFailureDocument> = emptyList(),
): QueryRunResult {
    val end = QueryResultCursor.parse(rows.size).fixtureValue()
    val result =
        QueryRunResult(
            question = question,
            items = BoundedProtocolList.create(rows).fixtureValue(),
            failures = BoundedProtocolList.create(failures).fixtureValue(),
            relationObservations = observations,
            retention = QueryResultRetention.Retained(recipeResult),
            presentationWindow =
                QueryRetainedPresentationWindow.create(
                        reference = recipeResult,
                        start = QueryResultCursor.Start,
                        end = end,
                        resultEnd = end,
                    )
                    .fixtureValue(),
            presentationOutput = output,
            evidenceWindow = evidenceWindow(observations.values.size + failures.size),
        )
    return result.copy(
        originalEvidenceSummary = QueryEvidenceSummaryState.Captured(QueryOriginalEvidenceSummaryDocument.from(result))
    )
}

/** One uncredited callable reference at [start] in [file], as Kast summarizes it. */
internal fun callableReference(file: String, start: Int, reason: QueryCallableReferenceReasonDocument) =
    QueryCallableReferenceDocument(
        ProtocolText.parse(file).fixtureValue(),
        ProtocolOffset.parse(start).fixtureValue(),
        reason,
    )

/** The result with [references] as the uncredited callable references of its captured evidence summary. */
internal fun QueryRunResult.withCallableReferences(vararg references: QueryCallableReferenceDocument): QueryRunResult {
    val captured = originalEvidenceSummary as QueryEvidenceSummaryState.Captured
    return copy(
        originalEvidenceSummary =
            QueryEvidenceSummaryState.Captured(
                captured.summary.copy(callableReferences = QueryCallableReferences.of(references.toList()))
            )
    )
}

/** The result with one omission of [reason] located at [start] until [end] in [file], as Kast summarizes it. */
internal fun QueryRunResult.withLocatedOmission(
    file: String,
    start: Int,
    end: Int,
    reason: RelationLimitationDocument,
): QueryRunResult {
    val captured = originalEvidenceSummary as QueryEvidenceSummaryState.Captured
    val sample =
        QueryOmissionSampleDocument(
            ProtocolText.parse(file).fixtureValue(),
            ProtocolOffset.parse(start).fixtureValue(),
            ProtocolOffset.parse(end).fixtureValue(),
            reason,
        )
    return copy(
        originalEvidenceSummary =
            QueryEvidenceSummaryState.Captured(
                captured.summary.copy(
                    omissionCount = ProtocolOffset.parse(1).fixtureValue(),
                    omissionReasons = BoundedProtocolList.create(listOf(reason)).fixtureValue(),
                    omissionSamples = QueryOmissionSamplesDocument.of(listOf(sample), unsampled = 0L),
                )
            )
    )
}

internal fun QueryRunResult.firstPage() = presentationPrefix(1).fixtureValue()

internal fun QueryRunResult.lastPage() = presentationSuffix(1).fixtureValue()

/** A retained read can advance the evidence cursor independently of its row cursor. */
internal fun QueryRunResult.afterFirstObservation(): QueryRunResult {
    val suffix = presentationSuffix(items.values.size + 1).fixtureValue()
    return copy(relationObservations = suffix.relationObservations, evidenceWindow = suffix.evidenceWindow)
}

internal fun deferredRow(ordinal: Int) =
    QueryResultItemDocument.DeferredDetail(
        detail(QueryEntryDetailTarget.ROW, ordinal, QueryEntryDetailSerialization.row(RecipeCallers.directRow))
    )

internal fun QueryRunResult.deferObservation(): QueryRunResult {
    val entry = QueryEntryDetailSerialization.evidence(this, 0).fixtureValue()
    return copy(
        relationObservations = bounded(),
        deferredEvidence = bounded(detail(QueryEntryDetailTarget.EVIDENCE, 0, entry)),
        evidenceWindow = evidenceWindow(1, deferred = 1),
    )
}

private fun evidenceWindow(count: Int, deferred: Int = 0): QueryEvidenceWindowDocument {
    val end = QueryEvidenceCursor.parse(count).fixtureValue()
    return QueryEvidenceWindowDocument.create(
            start = QueryEvidenceCursor.Start,
            end = end,
            total = end,
            deferredCount = deferred,
        )
        .fixtureValue()
}

private fun detail(target: QueryEntryDetailTarget, ordinal: Int, entry: QueryEntryDetailSerialization.Entry) =
    QueryDeferredDetailDocument(
        QueryEntryDetailSelectorDocument(
            result = recipeResult,
            section = QueryEntryDetailSection.CANONICAL_ENTRY_JSON,
            target = target,
            ordinal = QueryResultCursor.parse(ordinal).fixtureValue(),
            kind = entry.kind,
            sha256 = text(QueryEntryDetailSerialization.digest(entry.text)),
            offset = offset(0),
        ),
        text(entry.meaning),
    )

internal fun callerEvidence(coverage: QueryRelationCoverageDocument) =
    bounded(
        QueryRelationObservationDocument(
            subject = QueryReferenceDocument.ExactSymbol(text("exact:v5:T")),
            relation = RelationKindDocument.CALLERS,
            provider = RelationProviderDocument.INTELLIJ_REFERENCES_V2,
            requestedDomain = QueryRelationRequestedDomainDocument.WORKSPACE,
            effectiveDomain =
                QueryRelationDomainDocument(
                    scope = QuerySemanticScopeDocument.Workspace,
                    sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_AND_TEST,
                    generatedSources = QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
                    libraries = QueryDiscoveryInclusionPolicyDocument.EXCLUDE,
                    sourceSets = QueryDiscoverySourceSetsDocument.All,
                    directory = null,
                    packageName = null,
                    declarationKinds = bounded(),
                ),
            domainFingerprint = QueryRelationDomainFingerprint.parse("b".repeat(64)).fixtureValue(),
            coverage = coverage,
            scopeExclusions = bounded(),
        )
    )

internal val incompleteCallers =
    QueryRelationCoverageDocument.TerminalIncomplete(
        QueryRelationLimitationsDocument.from(listOf(RelationLimitationDocument.PROVIDER_INCOMPLETE)).fixtureValue()
    )

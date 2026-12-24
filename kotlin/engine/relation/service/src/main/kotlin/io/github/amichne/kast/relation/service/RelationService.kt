package io.github.amichne.kast.relation.service

import io.github.amichne.kast.kernel.KastObservability
import io.github.amichne.kast.kernel.KastSpanCompletion
import io.github.amichne.kast.kernel.KastSpanCount
import io.github.amichne.kast.kernel.KastSpanFailure
import io.github.amichne.kast.kernel.KastSpanMeasurement
import io.github.amichne.kast.kernel.KastSpanName
import io.github.amichne.kast.kernel.KastSpanObservation
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationCompilerPort
import io.github.amichne.kast.relation.contract.RelationCompilerRejection
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationEvidenceSources
import io.github.amichne.kast.relation.contract.RelationOperations
import io.github.amichne.kast.relation.contract.RelationReadRejection
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.relation.contract.evidenceSources
import io.github.amichne.kast.symbol.contract.SourceRootCoverage
import io.github.amichne.kast.symbol.contract.SourceRootCoveragePort
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.SemanticReadValidation
import io.github.amichne.kast.workspace.contract.SemanticReadValidationPort
import io.github.amichne.kast.workspace.contract.WorkspaceInspectionOperations
import io.github.amichne.kast.workspace.contract.semanticReadValidation

/**
 * Current-authority admission owner for query and traversal one-hop relation reads. [sourceRoots] must cover the
 * sources that a request's completeness rests on before the compiler enumerates them. A subject is one retained
 * declaration, so its own scope needs none.
 */
class RelationService(
    private val authorities: SemanticReadValidationPort,
    private val compiler: RelationCompilerPort,
    private val sourceRoots: SourceRootCoveragePort,
    private val observability: KastObservability = KastObservability.Disabled,
) : RelationOperations {
    constructor(
        workspaces: WorkspaceInspectionOperations,
        compiler: RelationCompilerPort,
        sourceRoots: SourceRootCoveragePort,
        observability: KastObservability = KastObservability.Disabled,
    ) : this(workspaces.semanticReadValidation(), compiler, sourceRoots, observability)

    /**
     * Proof transition: `(WorkspaceRuntimeState, RelationRequest, RelationCompilation) -> RelationReadResult`.
     *
     * A complete or qualified result establishes that the exact subject remained current before and after compiler work
     * and the detached output retained request ownership, meaning, authority, exact fact coverage, and continuation
     * binding, and that every owned root that holds source among its [RelationEvidenceSources] was imported.
     * [RelationReadRejection] and [RelationReadResult.SourceRootsNotImported] are the closed expected failures.
     * Workspace observation, source-root coverage and compiler execution are the only effects.
     */
    override suspend fun read(request: RelationRequest): RelationReadResult =
        observability.inSpan(KastSpanName.RELATION_READ) { span ->
            readObserved(request).also { result -> span.observe(result.traceObservation()) }
        }

    private suspend fun readObserved(request: RelationRequest): RelationReadResult {
        when (
            val admission =
                admitCurrentLease(
                    request.subject.lease,
                    RelationAdmissionPhase.INITIAL,
                )
        ) {
            RelationLeaseAdmission.Admitted -> Unit
            is RelationLeaseAdmission.Rejected -> return RelationReadResult.Rejected(admission.reason)
        }
        val imported =
            when (val coverage = sourceRoots.cover(request.evidenceSources())) {
                is SourceRootCoverage.Imported -> coverage.proof
                is SourceRootCoverage.NotImported -> return RelationReadResult.SourceRootsNotImported(coverage.roots)
            }
        val compilation = compiler.read(request, imported)
        when (
            val admission =
                admitCurrentLease(
                    request.subject.lease,
                    RelationAdmissionPhase.REVALIDATION,
                )
        ) {
            RelationLeaseAdmission.Admitted -> Unit
            is RelationLeaseAdmission.Rejected -> return RelationReadResult.Rejected(admission.reason)
        }
        return when (compilation) {
            is RelationCompilation.Complete -> {
                when (compilation.admitFor(request)) {
                    RelationCompilerOutputAdmission.Admitted ->
                        RelationReadResult.Complete(compilation.batch, compilation.coverage, imported)
                    RelationCompilerOutputAdmission.Rejected -> contractRejected()
                }
            }
            is RelationCompilation.Qualified -> {
                when (compilation.admitFor(request)) {
                    RelationCompilerOutputAdmission.Admitted ->
                        RelationReadResult.Qualified(compilation.batch, compilation.coverage, imported)
                    RelationCompilerOutputAdmission.Rejected -> contractRejected()
                }
            }
            is RelationCompilation.Rejected -> RelationReadResult.Rejected(compilation.reason.toPublicRejection())
        }
    }

    /**
     * Proof transition: `(WorkspaceRuntimeState, SemanticReadLease, RelationAdmissionPhase) -> RelationLeaseAdmission`.
     *
     * [RelationLeaseAdmission.Admitted] establishes the exact ready root and authority.
     * [RelationLeaseAdmission.Rejected] preserves unavailable, root-mismatch, and stale-authority states as
     * [RelationReadRejection]. Raw state extraction remains at workspace publication.
     */
    private suspend fun admitCurrentLease(
        expected: SemanticReadAuthority,
        phase: RelationAdmissionPhase,
    ): RelationLeaseAdmission =
        when (authorities.validate(expected)) {
            SemanticReadValidation.CURRENT -> RelationLeaseAdmission.Admitted
            SemanticReadValidation.UNAVAILABLE ->
                RelationLeaseAdmission.Rejected(
                    when (phase) {
                        RelationAdmissionPhase.INITIAL -> RelationReadRejection.WORKSPACE_NOT_READY
                        RelationAdmissionPhase.REVALIDATION -> RelationReadRejection.STALE_GENERATION
                    }
                )
            SemanticReadValidation.ROOT_MISMATCH ->
                RelationLeaseAdmission.Rejected(RelationReadRejection.WORKSPACE_ROOT_MISMATCH)
            SemanticReadValidation.MOVED -> RelationLeaseAdmission.Rejected(RelationReadRejection.STALE_GENERATION)
        }
}

private fun RelationReadResult.traceObservation(): KastSpanObservation =
    when (this) {
        is RelationReadResult.Complete -> batch.completeObservation()
        is RelationReadResult.Qualified -> batch.qualifiedObservation()
        is RelationReadResult.SourceRootsNotImported ->
            KastSpanObservation(KastSpanCompletion.Rejected(KastSpanFailure.RELATION_QUERY_REJECTED))
        is RelationReadResult.Rejected ->
            KastSpanObservation(
                KastSpanCompletion.Rejected(
                    when (reason) {
                        RelationReadRejection.WORKSPACE_NOT_READY -> KastSpanFailure.RELATION_WORKSPACE_NOT_READY
                        RelationReadRejection.WORKSPACE_ROOT_MISMATCH,
                        RelationReadRejection.STALE_GENERATION -> KastSpanFailure.RELATION_WORKSPACE_MOVED
                        RelationReadRejection.SCOPE_REJECTED,
                        RelationReadRejection.SCOPE_SOURCE_SET_NOT_IN_MODEL,
                        RelationReadRejection.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
                        RelationReadRejection.SCOPE_DIRECTORY_ABSENT,
                        RelationReadRejection.WORKSPACE_INDEX_UNAVAILABLE,
                        RelationReadRejection.STALE_SELECTOR,
                        RelationReadRejection.OUTSIDE_SCOPE,
                        RelationReadRejection.AMBIGUOUS_SUBJECT,
                        RelationReadRejection.UNSUPPORTED_SUBJECT,
                        RelationReadRejection.COMPILER_IDENTITY_UNAVAILABLE,
                        RelationReadRejection.CONTINUATION_CURSOR_MOVED,
                        RelationReadRejection.COMPILER_CONTRACT_VIOLATION -> KastSpanFailure.RELATION_QUERY_REJECTED
                        RelationReadRejection.COMPILER_RUNTIME_FAILURE,
                        RelationReadRejection.COMPILER_LINKAGE_FAILURE -> KastSpanFailure.RELATION_COMPILER_FAILED
                    }
                )
            )
    }

private fun RelationBatch.completeObservation(): KastSpanObservation =
    KastSpanObservation(KastSpanCompletion.Complete, measurements())

private fun RelationBatch.qualifiedObservation(): KastSpanObservation =
    KastSpanObservation(KastSpanCompletion.Qualified, measurements())

private fun RelationBatch.measurements(): Set<KastSpanMeasurement> =
    setOf(
        KastSpanMeasurement.RecordCount(exactSpanCount(semanticResultCount.toLong())),
        KastSpanMeasurement.WorkUnitCount(exactSpanCount(examinedWorkUnits.value)),
    )

private fun exactSpanCount(raw: Long): KastSpanCount =
    when (val parsed = KastSpanCount.parse(raw)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("A proven relation measurement cannot be negative")
    }

private enum class RelationAdmissionPhase {
    INITIAL,
    REVALIDATION,
}

private sealed interface RelationLeaseAdmission {
    data object Admitted : RelationLeaseAdmission

    data class Rejected(val reason: RelationReadRejection) : RelationLeaseAdmission
}

private enum class RelationCompilerOutputAdmission {
    Admitted,
    Rejected,
}

/**
 * Proof transition: `(RelationCompilation.Complete, RelationRequest) -> RelationCompilerOutputAdmission`.
 *
 * Admitted proves exact request identity, count, and fact ownership. Rejected is the closed compiler-contract failure
 * consumed at the public service boundary.
 */
private fun RelationCompilation.Complete.admitFor(request: RelationRequest): RelationCompilerOutputAdmission {
    if (
        batch.request !== request ||
            coverage.exactCount.value != batch.semanticResultCount ||
            batch.resultCount.value != batch.semanticResultCount
    ) {
        return RelationCompilerOutputAdmission.Rejected
    }
    if (
        batch.referenceOccurrences.any {
            it.target !== request.subject ||
                it.authority != request.subject.lease.identity ||
                it.meaning != request.meaning
        }
    ) {
        return RelationCompilerOutputAdmission.Rejected
    }
    return batch.facts.admitFor(request.subject, request)
}

/**
 * Proof transition: `(RelationCompilation.Qualified, RelationRequest) -> RelationCompilerOutputAdmission`.
 *
 * Admitted proves request identity, known-minimum count, non-empty limitations, continuation binding, and fact
 * ownership. Rejected is the closed compiler-contract failure.
 */
private fun RelationCompilation.Qualified.admitFor(request: RelationRequest): RelationCompilerOutputAdmission {
    if (batch.request !== request || !admittedCount() || coverage.limitations.isEmpty())
        return RelationCompilerOutputAdmission.Rejected
    val resumable = coverage as? io.github.amichne.kast.relation.contract.RelationIncompleteCoverage.Resumable
    if (resumable != null && !resumable.continuation.admits(request)) return RelationCompilerOutputAdmission.Rejected
    if (
        batch.referenceOccurrences.any {
            it.target !== request.subject ||
                it.authority != request.subject.lease.identity ||
                it.meaning != request.meaning
        }
    ) {
        return RelationCompilerOutputAdmission.Rejected
    }
    return batch.facts.admitFor(request.subject, request)
}

private fun List<io.github.amichne.kast.relation.contract.RelationFact>.admitFor(
    subject: RelationEndpoint,
    request: RelationRequest,
): RelationCompilerOutputAdmission =
    if (
        all { fact ->
            fact.subject === subject &&
                fact.meaning == request.meaning &&
                fact.authority == subject.lease.identity &&
                fact.source.lease == subject.lease &&
                fact.target.lease == subject.lease &&
                request.admitsEndpoint(fact.source) &&
                request.admitsEndpoint(fact.target)
        }
    ) {
        RelationCompilerOutputAdmission.Admitted
    } else {
        RelationCompilerOutputAdmission.Rejected
    }

private fun contractRejected(): RelationReadResult.Rejected =
    RelationReadResult.Rejected(RelationReadRejection.COMPILER_CONTRACT_VIOLATION)

private fun RelationCompilerRejection.toPublicRejection(): RelationReadRejection =
    when (this) {
        RelationCompilerRejection.WORKSPACE_ROOT_MISMATCH -> RelationReadRejection.WORKSPACE_ROOT_MISMATCH
        RelationCompilerRejection.GENERATION_MOVED -> RelationReadRejection.STALE_GENERATION
        RelationCompilerRejection.SCOPE_REJECTED -> RelationReadRejection.SCOPE_REJECTED
        RelationCompilerRejection.SCOPE_SOURCE_SET_NOT_IN_MODEL -> RelationReadRejection.SCOPE_SOURCE_SET_NOT_IN_MODEL
        RelationCompilerRejection.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS ->
            RelationReadRejection.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS
        RelationCompilerRejection.SCOPE_DIRECTORY_ABSENT -> RelationReadRejection.SCOPE_DIRECTORY_ABSENT
        RelationCompilerRejection.WORKSPACE_INDEX_UNAVAILABLE -> RelationReadRejection.WORKSPACE_INDEX_UNAVAILABLE
        RelationCompilerRejection.STALE_SELECTOR -> RelationReadRejection.STALE_SELECTOR
        RelationCompilerRejection.OUTSIDE_SCOPE -> RelationReadRejection.OUTSIDE_SCOPE
        RelationCompilerRejection.AMBIGUOUS_SUBJECT -> RelationReadRejection.AMBIGUOUS_SUBJECT
        RelationCompilerRejection.UNSUPPORTED_SUBJECT -> RelationReadRejection.UNSUPPORTED_SUBJECT
        RelationCompilerRejection.COMPILER_IDENTITY_UNAVAILABLE -> RelationReadRejection.COMPILER_IDENTITY_UNAVAILABLE
        RelationCompilerRejection.CONTINUATION_CURSOR_MOVED -> RelationReadRejection.CONTINUATION_CURSOR_MOVED
        RelationCompilerRejection.COMPILER_CONTRACT_VIOLATION -> RelationReadRejection.COMPILER_CONTRACT_VIOLATION
        RelationCompilerRejection.COMPILER_RUNTIME_FAILURE -> RelationReadRejection.COMPILER_RUNTIME_FAILURE
        RelationCompilerRejection.COMPILER_LINKAGE_FAILURE -> RelationReadRejection.COMPILER_LINKAGE_FAILURE
    }

private fun RelationCompilation.Qualified.admittedCount(): Boolean =
    coverage.knownMinimum.value == batch.semanticResultCount && batch.resultCount.value == batch.semanticResultCount

private fun io.github.amichne.kast.relation.contract.RelationContinuation.admits(request: RelationRequest): Boolean {
    if (subject != request.subject.fingerprint || scope != request.scopeFingerprint || meaning != request.meaning)
        return false
    return authority == request.subject.lease.identity &&
        nextProviderCursor.provider == request.providerCursor.provider &&
        nextProviderCursor.nextPosition.value >= request.providerCursor.nextPosition.value
}

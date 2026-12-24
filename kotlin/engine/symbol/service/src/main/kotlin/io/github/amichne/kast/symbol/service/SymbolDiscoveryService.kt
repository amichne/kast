package io.github.amichne.kast.symbol.service

import io.github.amichne.kast.kernel.KastObservability
import io.github.amichne.kast.kernel.KastSpanCompletion
import io.github.amichne.kast.kernel.KastSpanCount
import io.github.amichne.kast.kernel.KastSpanFailure
import io.github.amichne.kast.kernel.KastSpanMeasurement
import io.github.amichne.kast.kernel.KastSpanName
import io.github.amichne.kast.kernel.KastSpanObservation
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolCompilation
import io.github.amichne.kast.symbol.contract.SymbolCompilerPort
import io.github.amichne.kast.symbol.contract.SymbolCompilerRejection
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryBatch
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOperations
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryOutcome
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryProgress
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRejection
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryRequest
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryResult
import io.github.amichne.kast.workspace.contract.ImportedSourceRoots
import io.github.amichne.kast.workspace.contract.SemanticReadValidation
import io.github.amichne.kast.workspace.contract.SemanticReadValidationPort
import io.github.amichne.kast.workspace.contract.WorkspaceInspectionOperations
import io.github.amichne.kast.workspace.contract.semanticReadValidation

/** Current-generation admission owner for query declaration discovery. */
class SymbolDiscoveryService(
    private val authorities: SemanticReadValidationPort,
    private val compiler: SymbolCompilerPort,
    private val observability: KastObservability = KastObservability.Disabled,
) : SymbolDiscoveryOperations {
    constructor(
        workspaces: WorkspaceInspectionOperations,
        compiler: SymbolCompilerPort,
        observability: KastObservability = KastObservability.Disabled,
    ) : this(workspaces.semanticReadValidation(), compiler, observability)

    /**
     * Proof transition: `(WorkspaceRuntimeState, SymbolDiscoveryRequest, SymbolCompilation) -> SymbolDiscoveryResult`.
     *
     * A discovered result establishes that only the current published lease reached compiler work and that the returned
     * scope, lease, candidate kind, and measured work remain within the request. [SymbolDiscoveryRejection] is the
     * closed expected failure. Workspace observation and compiler execution are the only outer effect boundaries.
     */
    override suspend fun discover(request: SymbolDiscoveryRequest): SymbolDiscoveryResult =
        observability.inSpan(KastSpanName.SYMBOL_DISCOVERY) { span ->
            discoverObserved(request).also { result -> span.observe(result.traceObservation()) }
        }

    private suspend fun discoverObserved(request: SymbolDiscoveryRequest): SymbolDiscoveryResult {
        if (request.remainder?.matches(request) == false)
            return SymbolDiscoveryResult.Rejected(SymbolDiscoveryRejection.COMPILER_CONTRACT_VIOLATION)
        when (authorities.validate(request.scope.lease)) {
            SemanticReadValidation.CURRENT -> Unit
            SemanticReadValidation.UNAVAILABLE ->
                return SymbolDiscoveryResult.Rejected(SymbolDiscoveryRejection.WORKSPACE_NOT_READY)
            SemanticReadValidation.ROOT_MISMATCH,
            SemanticReadValidation.MOVED ->
                return SymbolDiscoveryResult.Rejected(SymbolDiscoveryRejection.STALE_GENERATION)
        }
        return when (val compilation = compiler.compile(request)) {
            is SymbolCompilation.Rejected ->
                SymbolDiscoveryResult.Rejected(
                    when (compilation.reason) {
                        SymbolCompilerRejection.SCOPE_REJECTED -> SymbolDiscoveryRejection.SCOPE_REJECTED
                        SymbolCompilerRejection.SCOPE_SOURCE_SET_NOT_IN_MODEL ->
                            SymbolDiscoveryRejection.SCOPE_SOURCE_SET_NOT_IN_MODEL
                        SymbolCompilerRejection.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS ->
                            SymbolDiscoveryRejection.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS
                        SymbolCompilerRejection.SCOPE_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS ->
                            SymbolDiscoveryRejection.SCOPE_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS
                        SymbolCompilerRejection.SCOPE_DIRECTORY_ABSENT ->
                            SymbolDiscoveryRejection.SCOPE_DIRECTORY_ABSENT
                        SymbolCompilerRejection.NAME_COMPILER_GENERATED ->
                            SymbolDiscoveryRejection.NAME_COMPILER_GENERATED
                        SymbolCompilerRejection.WORKSPACE_INDEX_UNAVAILABLE ->
                            SymbolDiscoveryRejection.WORKSPACE_INDEX_UNAVAILABLE
                        SymbolCompilerRejection.PROVIDER_UNAVAILABLE -> SymbolDiscoveryRejection.PROVIDER_UNAVAILABLE
                        SymbolCompilerRejection.INTERNAL_INVARIANT ->
                            SymbolDiscoveryRejection.COMPILER_CONTRACT_VIOLATION
                    }
                )
            is SymbolCompilation.SourceRootsNotImported ->
                SymbolDiscoveryResult.SourceRootsNotImported(compilation.roots)
            is SymbolCompilation.Compiled -> admitCompilation(request, compilation.outcome, compilation.imported)
        }
    }

    /**
     * Proof transition: `(SymbolDiscoveryRequest, SymbolDiscoveryOutcome, WorkspaceRuntimeState) ->
     * SymbolDiscoveryResult`.
     *
     * A discovered result establishes that readiness remained current through compilation and that lease, scope, kind,
     * and work measures match the request. [SymbolDiscoveryRejection] is the closed expected failure. The final
     * workspace observation is the only effect boundary.
     */
    private suspend fun admitCompilation(
        request: SymbolDiscoveryRequest,
        outcome: SymbolDiscoveryOutcome,
        imported: ImportedSourceRoots,
    ): SymbolDiscoveryResult {
        if (authorities.validate(request.scope.lease) != SemanticReadValidation.CURRENT) {
            return SymbolDiscoveryResult.Rejected(SymbolDiscoveryRejection.STALE_GENERATION)
        }
        val batch =
            when (outcome) {
                is SymbolDiscoveryOutcome.Complete -> outcome.batch
                is SymbolDiscoveryOutcome.Qualified -> outcome.batch
            }
        val progressHolds =
            when (val progress = outcome.progress) {
                SymbolDiscoveryProgress.Exhausted,
                is SymbolDiscoveryProgress.Blocked -> true
                is SymbolDiscoveryProgress.Resumable ->
                    progress.remainder.matches(request) &&
                        (request.remainder?.let(progress.remainder::advancesFrom) ?: true)
            }
        val contractHolds =
            progressHolds &&
                batch.lease == request.scope.lease &&
                batch.scope == request.scope.scope &&
                batch.constraints == request.constraints &&
                request.budget.resources.permitsWork(batch.examinedWorkUnits.value) &&
                batch.candidates.all(request.target::admits)
        return if (contractHolds) {
            SymbolDiscoveryResult.Discovered(outcome, imported)
        } else {
            SymbolDiscoveryResult.Rejected(SymbolDiscoveryRejection.COMPILER_CONTRACT_VIOLATION)
        }
    }
}

private fun SymbolDiscoveryResult.traceObservation(): KastSpanObservation =
    when (this) {
        is SymbolDiscoveryResult.Discovered ->
            when (val discovered = outcome) {
                is SymbolDiscoveryOutcome.Complete -> discovered.batch.completeObservation()
                is SymbolDiscoveryOutcome.Qualified -> discovered.batch.qualifiedObservation()
            }
        is SymbolDiscoveryResult.Rejected ->
            KastSpanObservation(
                KastSpanCompletion.Rejected(
                    when (reason) {
                        SymbolDiscoveryRejection.WORKSPACE_NOT_READY -> KastSpanFailure.SYMBOL_WORKSPACE_NOT_READY
                        SymbolDiscoveryRejection.STALE_GENERATION -> KastSpanFailure.SYMBOL_STALE_GENERATION
                        SymbolDiscoveryRejection.SCOPE_REJECTED,
                        SymbolDiscoveryRejection.SCOPE_SOURCE_SET_NOT_IN_MODEL,
                        SymbolDiscoveryRejection.SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
                        SymbolDiscoveryRejection.SCOPE_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS,
                        SymbolDiscoveryRejection.SCOPE_DIRECTORY_ABSENT,
                        SymbolDiscoveryRejection.NAME_COMPILER_GENERATED,
                        SymbolDiscoveryRejection.WORKSPACE_INDEX_UNAVAILABLE,
                        SymbolDiscoveryRejection.PROVIDER_UNAVAILABLE,
                        SymbolDiscoveryRejection.COMPILER_CONTRACT_VIOLATION -> KastSpanFailure.SYMBOL_QUERY_REJECTED
                    }
                )
            )
        is SymbolDiscoveryResult.SourceRootsNotImported ->
            KastSpanObservation(KastSpanCompletion.Rejected(KastSpanFailure.SYMBOL_QUERY_REJECTED))
    }

private fun SymbolDiscoveryBatch.completeObservation(): KastSpanObservation =
    KastSpanObservation(KastSpanCompletion.Complete, measurements())

private fun SymbolDiscoveryBatch.qualifiedObservation(): KastSpanObservation =
    KastSpanObservation(KastSpanCompletion.Qualified, measurements())

private fun SymbolDiscoveryBatch.measurements(): Set<KastSpanMeasurement> =
    setOf(
        KastSpanMeasurement.RecordCount(exactSpanCount(candidates.size.toLong())),
        KastSpanMeasurement.WorkUnitCount(exactSpanCount(examinedWorkUnits.value)),
    )

private fun exactSpanCount(raw: Long): KastSpanCount =
    when (val parsed = KastSpanCount.parse(raw)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("A proven discovery measurement cannot be negative")
    }

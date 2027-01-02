package io.github.amichne.kast.runtime.hosted.replacement

import io.github.amichne.kast.change.protocol.replacement.CallReplacementLookup
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.CallReplacementReadFailureDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionModeDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.query.contract.QueryBudget
import io.github.amichne.kast.query.protocol.CanonicalQueryProtocol
import io.github.amichne.kast.query.protocol.CanonicalSelectorDecoding
import io.github.amichne.kast.query.protocol.QueryInvocationPolicy
import io.github.amichne.kast.query.protocol.QueryReferenceAuthority
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.symbol.contract.CandidateSelector
import io.github.amichne.kast.symbol.contract.DeclarationKey
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/** The limits of each query that looks for a declaration. */
internal class RecipeDeclarationQueries(
    val budget: QueryBudget,
    val policy: QueryInvocationPolicy,
    val mode: QueryExecutionModeDocument,
)

/**
 * Runs the same query as `kast query run` with a key source, so a key has one meaning in both commands. An issued
 * occurrence passes the same check as in `kast source read`.
 */
internal class QueriedCallReplacementLookup(
    private val protocol: CanonicalQueryProtocol,
    private val references: QueryReferenceAuthority,
    private val authority: SemanticReadAuthority,
    private val queries: RecipeDeclarationQueries,
) : CallReplacementLookup {
    override suspend fun declaration(
        key: DeclarationKey.Source
    ): Refinement<SymbolSelector, CallReplacementPlanRejection> =
        when (
            val outcome =
                protocol.execute(
                    request = request(key),
                    lease = authority,
                    budget = queries.budget,
                    policy = queries.policy,
                )
        ) {
            is OperationOutcome.Complete ->
                when (val item = outcome.evidence.payload.items.values.singleOrNull()) {
                    is QueryResultItemDocument.ExactSymbol -> restore(item.ref.token)
                    null,
                    is QueryResultItemDocument.DeferredDetail,
                    is QueryResultItemDocument.ImpactWitness,
                    is QueryResultItemDocument.ValuePath,
                    is QueryResultItemDocument.Occurrence,
                    is QueryResultItemDocument.ReferenceOccurrence,
                    is QueryResultItemDocument.TraversalRecord,
                    is QueryResultItemDocument.BindingRow -> searchRejected
                }
            is OperationOutcome.Qualified -> searchRejected
            is OperationOutcome.Rejected -> Refinement.Rejected(outcome.reason.rejection())
        }

    private fun restore(token: ProtocolText): Refinement<SymbolSelector, CallReplacementPlanRejection> =
        when (val restored = references.restoreExact(token, authority)) {
            is CanonicalSelectorDecoding.Decoded -> Refinement.Refined(restored.value)
            is CanonicalSelectorDecoding.Rejected -> workspaceChanged
        }

    override fun occurrence(call: ProtocolText): Refinement<RelationOccurrence, CallReplacementPlanRejection> =
        when (val restored = references.restoreCandidate(call, authority)) {
            is CanonicalSelectorDecoding.Decoded ->
                when (val candidate = restored.value) {
                    is CandidateSelector.Range -> candidate.occurrence()
                    is CandidateSelector.Declaration -> workspaceChanged
                }
            is CanonicalSelectorDecoding.Rejected -> workspaceChanged
        }

    private fun CandidateSelector.Range.occurrence(): Refinement<RelationOccurrence, CallReplacementPlanRejection> =
        when (
            val place =
                RelationOccurrence.fromBoundary(
                    file = file,
                    rawStartInclusive = startInclusive.value,
                    rawEndExclusive = endExclusive.value,
                )
        ) {
            is Refinement.Refined -> place
            is Refinement.Rejected -> workspaceChanged
        }

    private fun request(key: DeclarationKey.Source) =
        QueryRunRequest.Run(
            from =
                QueryFromDocument.DeclarationKey(
                    DeclarationKeyDocument.from(key),
                    QueryScopeDocument(sourceSets = null, directory = null, packageName = null),
                ),
            steps = empty(),
            output = QueryOutputDocument.Symbols(empty()),
            execution =
                QueryExecutionDocument(
                    QueryExecutionKindDocument.EXHAUSTIVE,
                    QueryExecutionBudgetDocument.INTERACTIVE,
                ),
            executionMode = queries.mode,
        )
}

private val workspaceChanged =
    Refinement.Rejected(CallReplacementPlanRejection.Read(CallReplacementReadFailureDocument.WORKSPACE_CHANGED))

private val searchRejected =
    Refinement.Rejected(CallReplacementPlanRejection.Read(CallReplacementReadFailureDocument.SEARCH_REJECTED))

private fun QueryRunRejection.rejection(): CallReplacementPlanRejection =
    when (this) {
        is QueryRunRejection.DeclarationKeyRejected ->
            CallReplacementPlanRejection.DeclarationKey(key, reason, candidates, omittedCandidates)
        is QueryRunRejection.ExecutionRejected ->
            unimportedSourceRoots?.let { CallReplacementPlanRejection.SourceRootsNotImported(it) }
                ?: CallReplacementPlanRejection.Read(CallReplacementReadFailureDocument.SEARCH_REJECTED)
        is QueryRunRejection.CompletionUnsupported,
        is QueryRunRejection.CompletionUnproven,
        is QueryRunRejection.ImpactExecutionRejected,
        is QueryRunRejection.ImpactSourceRejected,
        is QueryRunRejection.ImpactPresentationRejected,
        QueryRunRejection.WorkspaceNotReady,
        is QueryRunRejection.DeclaredEffectSetRejected,
        is QueryRunRejection.ReferenceRejected,
        is QueryRunRejection.StepReferenceRejected,
        is QueryRunRejection.SourceRejected ->
            CallReplacementPlanRejection.Read(CallReplacementReadFailureDocument.SEARCH_REJECTED)
    }

private fun <Value> empty(): BoundedProtocolList<Value> =
    when (val list = BoundedProtocolList.create(emptyList<Value>())) {
        is Refinement.Refined -> list.value
        is Refinement.Rejected -> error("An empty list is always within its bound")
    }

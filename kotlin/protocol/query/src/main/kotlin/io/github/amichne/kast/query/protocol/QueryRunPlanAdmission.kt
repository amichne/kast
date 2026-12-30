package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.query.contract.AdmittedQueryPlan
import io.github.amichne.kast.query.contract.QueryBudget
import io.github.amichne.kast.query.contract.QueryImpactPeerSiteAdmission
import io.github.amichne.kast.query.contract.QueryPlanAdmission
import io.github.amichne.kast.query.contract.QueryPlanCompiler
import io.github.amichne.kast.relation.contract.ValueProducerSeedCompilerPort
import io.github.amichne.kast.symbol.contract.ExactRevalidationPolicy
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/** Proves that the source, the steps and the output of a run fit together, and restores the inputs that it names. */
internal class QueryRunPlanAdmission(
    private val state: QueryStateStore,
    private val authority: QueryReferenceAuthority,
    private val producerSeeds: ValueProducerSeedCompilerPort,
    private val peerSiteAdmissions: List<QueryImpactPeerSiteAdmission>,
) {
    /** A restored checkpoint already contains the plan proven for this exact request and lease. */
    suspend fun admit(
        request: QueryRunRequest.Run,
        subqueries: QuerySubqueryAnswers,
        lease: SemanticReadAuthority,
        owner: QueryInputOwner,
        budget: QueryBudget,
    ): Refinement<QueryPlanAcquisition, QueryRunRejection> {
        val retained =
            when (val restored = QueryRetainedInputAdmission(state).restore(request, lease, owner)) {
                is Refinement.Refined -> restored.value
                is Refinement.Rejected -> return restored
            }
        val source = request.from
        val peerSelections =
            when (val selected = source.peerSelections(lease)) {
                is Refinement.Refined -> selected.value
                is Refinement.Rejected -> return selected
            }
        val admissionAuthority = admissionAuthority(authority, request, lease, peers = peerSelections)
        val impact =
            when (val admitted = admitImpactSource(source, lease, admissionAuthority, budget)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return admitted
            }
        val syntax =
            when (
                val admitted =
                    request
                        .admitSyntax(
                            lease = lease,
                            authority = admissionAuthority,
                            inputs = QueryStepInputs(retained, subqueries),
                            impact =
                                if (source is QueryFromDocument.Impact && impact != null) mapOf(source to impact.source)
                                else emptyMap(),
                        )
                        .refinePlanSyntax()
            ) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return admitted
            }
        return when (val admitted = QueryPlanCompiler.admit(syntax)) {
            is QueryPlanAdmission.Admitted ->
                Refinement.Refined(QueryPlanAcquisition(admitted.plan, impact?.examinedWork ?: 0L))
            is QueryPlanAdmission.Rejected -> Refinement.Rejected(admitted.failure.protocolRejection())
        }
    }

    private suspend fun admitImpactSource(
        source: QueryFromDocument,
        lease: SemanticReadAuthority,
        admissionAuthority: QueryReferenceAuthority,
        budget: QueryBudget,
    ): Refinement<QueryImpactSourceAdmission?, QueryRunRejection> =
        if (source is QueryFromDocument.Impact)
            source.investigation.admitImpact(
                lease = lease,
                authority = admissionAuthority,
                compiler = producerSeeds,
                budget = budget,
                peerAdmissions = peerSiteAdmissions,
            )
        else Refinement.Refined(null)
}

internal data class QueryPlanAcquisition(val plan: AdmittedQueryPlan, val examinedWork: Long)

private fun QueryFromDocument.peerSelections(
    lease: SemanticReadAuthority
): Refinement<List<QueryImpactPeerSelection>, QueryRunRejection> =
    if (this is QueryFromDocument.Impact) investigation.selectPeerSites(lease) else Refinement.Refined(emptyList())

private suspend fun admissionAuthority(
    authority: QueryReferenceAuthority,
    request: QueryRunRequest.Run,
    lease: SemanticReadAuthority,
    peers: List<QueryImpactPeerSelection>,
): QueryReferenceAuthority {
    val sourceReferences =
        (request.from as? QueryFromDocument.References)
            ?.values
            ?.values
            ?.filterIsInstance<QueryReferenceDocument.ExactSymbol>()
            ?.map { it.token }
            .orEmpty()
    val concatenatedReferences =
        request.steps.values
            .filterIsInstance<QueryStepDocument.Concat>()
            .mapNotNull { it.input as? QueryFromDocument.References }
            .flatMap { it.values.values.map(QueryReferenceDocument.ExactSymbol::token) }
    val impactReferences =
        (request.from as? QueryFromDocument.Impact)
            ?.investigation
            ?.let { investigation ->
                investigation.seeds.values.flatMap { seed -> listOf(seed.enclosing, seed.callable) } +
                    investigation.declarations.values
                        .filter { declaration -> peers.none { declaration in it.declarations } }
                        .map { declaration -> declaration.reference }
            }
            .orEmpty()
    val references = sourceReferences + concatenatedReferences + impactReferences
    return if (references.isEmpty()) authority
    else authority.admitReadReferences(references, lease, ExactRevalidationPolicy.CURRENT_DECLARATION)
}

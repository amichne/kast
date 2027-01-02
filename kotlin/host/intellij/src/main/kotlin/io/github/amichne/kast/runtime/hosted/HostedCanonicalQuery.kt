package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.components.service
import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.AdmittedExecutionBudget
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence
import io.github.amichne.kast.protocol.contract.ExecutionBudgetReport
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.query.contract.QueryPresentationExecution
import io.github.amichne.kast.query.protocol.CanonicalDiagnosticCheckProtocol
import io.github.amichne.kast.query.protocol.CanonicalQueryProtocol
import io.github.amichne.kast.query.protocol.peerRejection
import io.github.amichne.kast.query.protocol.selectPeerSites
import io.github.amichne.kast.query.service.QueryService
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects
import io.github.amichne.kast.runtime.hosted.effects.HostedCallbackEffectAdmission
import io.github.amichne.kast.runtime.hosted.effects.admitDeclaredEffectSets
import io.github.amichne.kast.runtime.hosted.effects.bind
import io.github.amichne.kast.runtime.hosted.effects.checkHostedDeclaredEffectSets
import io.github.amichne.kast.runtime.hosted.inspection.runHostedInspection
import io.github.amichne.kast.runtime.hosted.replacement.planHostedCallReplacement
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryService
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadDeadline
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedReadReplayPolicy
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadResult
import kotlinx.coroutines.currentCoroutineContext

/** One request deadline owns both presemantic recovery and the admitted canonical evaluation. */
internal suspend fun HostedQueryService.dispatchRead(
    project: Project,
    request: HostedRequest.Read,
    trace: HostedTransportTrace,
    limits: ReadLimits,
): HostedResponse {
    val budget = request.executionBudget()
    val deadline = HostedReadDeadline(limits, HostedReadClock::now, budget, hostedReadPublicationAdmission)
    return when (
        val result =
            retryPresemanticIndexing(
                read = {
                    read(
                        endpoint,
                        request.root,
                        outcome = { it.outcome },
                        executionBudget = budget,
                        publication = hostedReadPublicationAdmission,
                        completion = request.completionPolicy(),
                        observeReadIdentity = trace::readIdentity,
                        deadline = deadline,
                        replay = HostedReadReplayPolicy.SINGLE_EVALUATION,
                    ) { context ->
                        evaluateHostedCanonicalQuery(project, context, request)
                            .withReadBudget(
                                ExecutionBudgetPresence.Present(ExecutionBudgetReport.from(context.executionBudget))
                            )
                    }
                },
                wait = { awaitHostedSmartMode(project, trace::smartModeWait, deadline) },
                deadline = deadline,
            )
    ) {
        is HostedSemanticReadResult.Completed -> result.value
        is HostedSemanticReadResult.Rejected ->
            HostedResponse.ReadRejected(result.failure, result.stage, result.executionBudget)
    }
}

/** Only the admitted project's pure query service and its bounded read ports enter this graph. */
internal suspend fun evaluateHostedCanonicalQuery(
    project: Project,
    context: HostedSemanticReadContext,
    request: HostedRequest.Read,
): HostedResponse {
    when (request) {
        is HostedRequest.Query -> {
            val admitted =
                when (val effects = admitHostedCallbackEffects(project, context, request)) {
                    is Refinement.Refined -> effects.value
                    is Refinement.Rejected -> return rejectedPeerQuery(effects.failure, context)
                }
            return withHostedServices(project, context, admitted.effects) { services ->
                evaluateHostedQuery(project, services, context, admitted.request)
            }
        }
        is HostedRequest.Source ->
            return withHostedServices(project, context, DeclaredCallbackEffects.None) { services ->
                evaluateHostedSource(project, services, context, request)
            }
        is HostedRequest.Diagnostic ->
            return withHostedServices(project, context, DeclaredCallbackEffects.None) { services ->
                evaluateHostedDiagnostic(project, services, context, request)
            }
        is HostedRequest.DeclaredEffectsCheck -> return checkHostedDeclaredEffectSets(project, context)
        is HostedRequest.PlanCallReplacement ->
            return withHostedServices(project, context, DeclaredCallbackEffects.None) { services ->
                planHostedCallReplacement(
                    project = project,
                    services = services,
                    context = context,
                    request = request.request,
                )
            }
        is HostedRequest.Inspect ->
            return withHostedServices(project, context, DeclaredCallbackEffects.None) { services ->
                runHostedInspection(
                    project = project,
                    services = services,
                    context = context,
                    request = request.request,
                )
            }
    }
}

private inline fun withHostedServices(
    project: Project,
    context: HostedSemanticReadContext,
    effects: DeclaredCallbackEffects,
    evaluate: (HostedSemanticServices) -> HostedResponse,
): HostedResponse =
    when (val admitted = admitHostedSemanticServices(project, context, effects)) {
        is Refinement.Refined -> evaluate(admitted.value)
        is Refinement.Rejected -> rejectedHostedEpoch(admitted.failure)
    }

/**
 * Declared effect set files are read and their rules bound before any semantic service exists, so a set failure costs
 * no read.
 */
private suspend fun admitHostedCallbackEffects(
    project: Project,
    context: HostedSemanticReadContext,
    request: HostedRequest.Query,
): Refinement<HostedCallbackEffectAdmission, QueryRunRejection> =
    when (
        val selected =
            request.request.admitDeclaredEffectSets(java.nio.file.Path.of(context.authority.workspaceRoot.value))
    ) {
        is Refinement.Refined -> selected.value.bind(project, context.authority.workspaceRoot)
        is Refinement.Rejected -> selected
    }

private suspend fun evaluateHostedQuery(
    project: Project,
    services: HostedSemanticServices,
    context: HostedSemanticReadContext,
    admittedRequest: QueryRunRequest,
): HostedResponse {
    val peerAdmissions =
        when (val admitted = prepareHostedPeerSites(admittedRequest, services, context)) {
            is HostedPeerSiteAdmissions.Admitted -> admitted.values
            is HostedPeerSiteAdmissions.HostedRejected -> return admitted.response
            is HostedPeerSiteAdmissions.QueryRejected -> return rejectedPeerQuery(admitted.cause, context)
            is HostedPeerSiteAdmissions.ProofRejected ->
                return rejectedPeerQuery(
                    admitted.cause.peerRejection(admitted.position),
                    context,
                )
        }
    val queryContinuations =
        when (val admitted = project.service<HostedQueryContinuations>().forEpoch(context.authority, context.limits)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return rejectedHostedEpoch(admitted.failure)
        }
    val callerContext = currentCoroutineContext()
    val publication = HostedQueryPublicationSession(context, admittedRequest)
    return QueryPresentationExecution.evaluateAndFit(
        evaluate = { presentationOwner ->
            hostedCanonicalQueryProtocol(
                    services,
                    context,
                    queryContinuations,
                    publication,
                    presentationOwner,
                    peerAdmissions,
                )
                .execute(
                    admittedRequest,
                    context.authority,
                    services.budgets.hostedQueryBudget,
                    hostedSymbolInvocationPolicy(context, callerContext),
                )
        },
        fit = { outcome -> fitHostedQueryOutcome(outcome, context, publication) },
    )
}

private fun fitHostedQueryOutcome(
    outcome: HostedQueryOutcome,
    context: HostedSemanticReadContext,
    publication: HostedQueryPublicationSession,
): HostedResponse {
    context.observation.phase(io.github.amichne.kast.workspace.intellij.read.IntellijReadPhase.ENCODING)
    return encodeHostedQueryResponse(
        semantic =
            outcome
                .withQueryDiagnosticIdentity(context.readTrace)
                .withQueryBudget(
                    io.github.amichne.kast.protocol.contract.ExecutionBudgetReport.from(context.executionBudget)
                ),
        limits = context.limits,
        observation = context.observation,
        maximumResults = context.executionBudget.results.effective,
        maximumBytes = context.executionBudget.returnedBytes.effective,
        published = publication::fitted,
        retain = publication::retain,
    )
}

private suspend fun prepareHostedPeerSites(
    request: QueryRunRequest,
    services: HostedSemanticServices,
    context: HostedSemanticReadContext,
): HostedPeerSiteAdmissions {
    val selections =
        when (val admitted = request.hostedPeerSelections(context.authority)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return HostedPeerSiteAdmissions.QueryRejected(admitted.failure)
        }
    return acquireHostedPeerSites(
        selections,
        services.budgets.hostedQueryBudget,
        services.acquisitionAccounting,
        observation = context.observation,
    )
}

private fun hostedCanonicalQueryProtocol(
    services: HostedSemanticServices,
    context: HostedSemanticReadContext,
    continuations: HostedQueryContinuations.Active,
    publication: HostedQueryPublicationSession,
    presentation: QueryPresentationExecution,
    peers: List<io.github.amichne.kast.query.contract.QueryImpactPeerSiteAdmission>,
): CanonicalQueryProtocol =
    CanonicalQueryProtocol(
        operations =
            QueryService(
                discovery = services.discovery,
                exact = services.exact,
                source = services.source(io.github.amichne.kast.source.contract.SourceReadContinuationPort.Cursorless),
                relations = services.relations,
                traversal = hostedTraversalOperations(services.relations, context.observation),
                traversalCeiling = services.budgets.hostedTraversalBudget,
                clock = HostedReadClock,
                valueFlow = services.valueFlow,
                presentation = presentation,
                checkpointObservation = hostedQueryCheckpointStorageObservation(context.observation),
                branchObservation = hostedQueryBranchObservation(context.readTrace),
                facts = services.facts,
            ),
        authority = services.readReferences,
        state = continuations.queryState,
        publication = publication,
        producerSeeds = services.producerSeeds,
        retentionObservation = hostedQueryResultRetentionObservation(context.observation),
        peerSiteAdmissions = peers,
    )

internal fun QueryRunRequest.hostedPeerSelections(
    authority: io.github.amichne.kast.workspace.contract.SemanticReadAuthority
): Refinement<List<io.github.amichne.kast.query.protocol.QueryImpactPeerSelection>, QueryRunRejection> =
    when (this) {
        is QueryRunRequest.Run ->
            when (val source = from) {
                is QueryFromDocument.Impact -> source.investigation.selectPeerSites(authority)
                is QueryFromDocument.DeclarationKey,
                is QueryFromDocument.Library,
                is QueryFromDocument.Location,
                is QueryFromDocument.References,
                is QueryFromDocument.Result,
                is QueryFromDocument.Symbols,
                is QueryFromDocument.TextWord -> Refinement.Refined(emptyList())
            }
        is QueryRunRequest.Resume,
        is QueryRunRequest.ReadResult -> Refinement.Refined(emptyList())
    }

private fun rejectedPeerQuery(cause: QueryRunRejection, context: HostedSemanticReadContext): HostedResponse {
    val rejected: HostedQueryOutcome = OperationOutcome.Rejected(cause)
    return encodeHostedQueryResponse(
        rejected.withQueryBudget(ExecutionBudgetReport.from(context.executionBudget)),
        context.limits,
        context.observation,
        context.executionBudget.results.effective,
        context.executionBudget.returnedBytes.effective,
    )
}

private suspend fun evaluateHostedDiagnostic(
    project: Project,
    services: HostedSemanticServices,
    context: HostedSemanticReadContext,
    request: HostedRequest.Diagnostic,
): HostedResponse {
    val retained =
        when (val admitted = project.service<HostedQueryContinuations>().forEpoch(context.authority, context.limits)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return rejectedHostedEpoch(admitted.failure)
        }
    val diagnosticResources =
        when (val grant = context.executionBudget) {
            is AdmittedExecutionBudget.Bounded -> grant.resources
            is AdmittedExecutionBudget.RunnerControlled ->
                return HostedResponse.Rejected(HostedEndpointFailure.INVALID_REQUEST)
        }
    val publication = HostedDiagnosticPublicationSession(context)
    val outcome =
        CanonicalDiagnosticCheckProtocol(
                services.diagnosticScans,
                services.diagnosticCoverage,
                services.readReferences,
                retained.diagnosticCheckpoints,
                publication,
            )
            .execute(request.request, context.authority, diagnosticResources)
    val response =
        encodeHostedDiagnosticResponse(
            outcome.withDiagnosticBudget(
                io.github.amichne.kast.protocol.contract.ExecutionBudgetReport.from(context.executionBudget)
            ),
            context.limits,
            context.executionBudget.returnedBytes.effective,
            context.executionBudget.results.effective,
            publication::retain,
        )
    if (response.outcome == io.github.amichne.kast.workspace.intellij.read.hosted.HostedEvaluationOutcome.REJECTED) {
        publication.discard()
        return response
    }
    return when (val fitted = publication.fitted(response)) {
        is Refinement.Refined -> response
        is Refinement.Rejected -> {
            publication.discard()
            HostedResponse.ReadRejected(
                fitted.failure,
                io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryStage.RESULT_DETACHED,
            )
        }
    }
}

internal fun rejectedHostedEpoch(
    failure: io.github.amichne.kast.workspace.contract.LiveSemanticReadFailure
): HostedResponse.ReadRejected =
    HostedResponse.ReadRejected(
        io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryFailure.LiveAuthority(failure),
        io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryStage.CONTENT_REVALIDATION,
    )

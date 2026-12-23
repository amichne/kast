package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.project.Project
import io.github.amichne.kast.change.protocol.CanonicalLiveChangePlanProtocol
import io.github.amichne.kast.change.protocol.LiveChangePlanRequestAdmission
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangePlanRejection
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedQueryService
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadResult

/** Planning reads end before durable issuance; writes will use a separate admission path. */
@Suppress("LongMethod") // One hosted read binds the intent before durable plan issuance.
internal suspend fun planHostedChange(
    project: Project,
    query: HostedQueryService,
    request: HostedRequest.PlanChange,
    limits: ReadLimits,
): HostedResponse {
    val plans =
        when (val opened = HostedChangeResources.open(request.root)) {
            is Refinement.Refined -> opened.value.plans
            is Refinement.Rejected -> return HostedResponse.ChangeRejected(opened.failure)
        }
    val prepared =
        when (
            val result =
                query.read(query.endpoint, request.root) { context ->
                    when (request.request.intent) {
                        is io.github.amichne.kast.protocol.contract.ChangeIntentDocument.AddDeclaration ->
                            prepareHostedAddDeclaration(project, context, request.request)
                        is io.github.amichne.kast.protocol.contract.ChangeIntentDocument.ReplaceBody ->
                            prepareHostedReplaceBody(project, context, request.request)
                        else ->
                            Refinement.Rejected(
                                HostedChangePlanningFailure.Canonical(ChangePlanRejection.UNSUPPORTED_HOSTED_INTENT)
                            )
                    }
                }
        ) {
            is HostedSemanticReadResult.Completed ->
                when (val planned = result.value) {
                    is Refinement.Refined -> planned.value
                    is Refinement.Rejected ->
                        return when (val failure = planned.failure) {
                            is HostedChangePlanningFailure.Read -> rejectedHostedEpoch(failure.reason)
                            is HostedChangePlanningFailure.Canonical ->
                                HostedResponse.Canonical.encode(
                                    CanonicalOperationWireBindings.changePlan,
                                    io.github.amichne.kast.kernel.OperationOutcome.Rejected(failure.reason),
                                    limits,
                                )
                            is HostedChangePlanningFailure.Evidence ->
                                HostedResponse.ChangeRejected(HostedChangeFailure.PlanningEvidence(failure.reason))
                        }
                }
            is HostedSemanticReadResult.Rejected -> {
                Logger.getInstance(HostedEndpointService::class.java)
                    .info("kast_change stage=${result.stage.name} outcome=REJECTED failure=READ_ADMISSION_REJECTED")
                return HostedResponse.Canonical.encode(
                    CanonicalOperationWireBindings.changePlan,
                    io.github.amichne.kast.kernel.OperationOutcome.Rejected(ChangePlanRejection.WORKSPACE_NOT_READY),
                    limits,
                )
            }
        }
    val protocol =
        CanonicalLiveChangePlanProtocol(
            admission = LiveChangePlanRequestAdmission { Refinement.Refined(prepared) },
            plans = plans,
        )
    return HostedResponse.Canonical.encode(
        CanonicalOperationWireBindings.changePlan,
        protocol.execute(request.request),
        limits,
    )
}

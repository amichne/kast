package io.github.amichne.kast.runtime.hosted

import kotlinx.serialization.Serializable

/** The endpoint's lifecycle stages and outcomes, and the observer that records them. */
internal enum class HostedEndpointStage {
    BIND,
    RECLAMATION_ADMISSION,
    RECLAMATION_DESCRIPTOR,
    RECLAMATION_RETIREMENT,
    ACCEPT,
    REQUEST,
    READINESS,
    RETIREMENT,
}

@Serializable
internal enum class HostedEndpointOutcome {
    STARTED,
    COMPLETED,
    PARTIAL,
    REJECTED,
    CANCELLED,
}

internal fun interface HostedEndpointObserver {
    fun observe(stage: HostedEndpointStage, outcome: HostedEndpointOutcome)

    fun transport(observation: HostedTransportObservation) = Unit

    fun smartModeWait(observation: HostedCorrelatedSmartModeWait) = Unit

    fun readIdentity(observation: HostedCorrelatedReadIdentity) = Unit

    fun responded(response: HostedResponse) {
        when (response) {
            is HostedResponse.Rejected -> rejected(HostedEndpointStage.REQUEST, response.failure)
            is HostedResponse.ModelRefreshRequired ->
                rejected(HostedEndpointStage.REQUEST, HostedEndpointFailure.MODEL_REFRESH_REQUIRED)
            is HostedResponse.Completed,
            is HostedResponse.ChangeRejected,
            is HostedResponse.ReadRejected,
            is HostedResponse.Canonical<*, *, *>,
            is HostedResponse.Oversized,
            is HostedResponse.EncodingRejected ->
                observe(
                    HostedEndpointStage.REQUEST,
                    when (response.outcome) {
                        io.github.amichne.kast.workspace.intellij.read.hosted.HostedEvaluationOutcome.EVALUATED,
                        io.github.amichne.kast.workspace.intellij.read.hosted.HostedEvaluationOutcome.COMPLETE ->
                            HostedEndpointOutcome.COMPLETED
                        io.github.amichne.kast.workspace.intellij.read.hosted.HostedEvaluationOutcome.PARTIAL ->
                            HostedEndpointOutcome.PARTIAL
                        io.github.amichne.kast.workspace.intellij.read.hosted.HostedEvaluationOutcome.REJECTED ->
                            HostedEndpointOutcome.REJECTED
                    },
                )
        }
    }

    fun rejected(stage: HostedEndpointStage, failure: HostedEndpointFailure) {
        observe(stage, HostedEndpointOutcome.REJECTED)
    }
}

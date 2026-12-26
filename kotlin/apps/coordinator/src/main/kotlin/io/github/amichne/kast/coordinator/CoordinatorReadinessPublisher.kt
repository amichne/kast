package io.github.amichne.kast.coordinator

internal sealed interface CoordinatorReadinessPublication {
    data object Ready : CoordinatorReadinessPublication

    data class Rejected(val failure: CoordinatorServerFailure) : CoordinatorReadinessPublication
}

/** Final activation publishes readiness once the semantic peer is captured. */
internal object CoordinatorReadinessPublisher {
    fun publish(
        readiness: OwnedCoordinatorServiceReadiness?,
        activity: CoordinatorStartupActivityPublisher,
        semanticPeer: SemanticCoordinatorPeer? = null,
    ): CoordinatorReadinessPublication {
        val stage = CoordinatorStartupStage.READINESS_PUBLICATION
        activity.started(stage)
        if (readiness?.ready(semanticPeer) != CoordinatorReadinessTransition.Rejected) {
            activity.completed(stage)
            return CoordinatorReadinessPublication.Ready
        }
        activity.rejected(stage, CoordinatorStartupRejection.Coordinator(CoordinatorServerFailure.READINESS_REJECTED))
        val _ = readiness.reject(CoordinatorServerFailure.READINESS_REJECTED)
        return CoordinatorReadinessPublication.Rejected(CoordinatorServerFailure.READINESS_REJECTED)
    }
}

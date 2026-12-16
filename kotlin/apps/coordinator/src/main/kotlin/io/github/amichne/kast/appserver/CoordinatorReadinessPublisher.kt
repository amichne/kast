package io.github.amichne.kast.appserver

internal sealed interface CoordinatorReadinessPublication {
    data object Ready : CoordinatorReadinessPublication

    data class Rejected(val failure: BrokerServerFailure) : CoordinatorReadinessPublication
}

/** Final activation publishes readiness once the semantic peer is captured. */
internal object CoordinatorReadinessPublisher {
    fun publish(
        readiness: OwnedBrokerServiceReadiness?,
        activity: BrokerStartupActivityPublisher,
        semanticPeer: SemanticCoordinatorPeer? = null,
    ): CoordinatorReadinessPublication {
        val stage = BrokerStartupStage.READINESS_PUBLICATION
        activity.started(stage)
        if (readiness?.ready(semanticPeer) != BrokerReadinessTransition.Rejected) {
            activity.completed(stage)
            return CoordinatorReadinessPublication.Ready
        }
        activity.rejected(stage, BrokerStartupRejection.Coordinator(BrokerServerFailure.READINESS_REJECTED))
        readiness.reject(BrokerServerFailure.READINESS_REJECTED)
        return CoordinatorReadinessPublication.Rejected(BrokerServerFailure.READINESS_REJECTED)
    }
}

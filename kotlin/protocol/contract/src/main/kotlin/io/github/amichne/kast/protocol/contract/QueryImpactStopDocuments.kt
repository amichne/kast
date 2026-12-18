@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

@Serializable
enum class ImpactExecutionStopKindDocument {
    CYCLE,
    CHECKPOINT_CAPACITY,
}

/**
 * Why unresolved paths stop: the terminal type of a value path that stops unresolved and the closed cause it names. A
 * stop names no site; the findings of the retained result place each one.
 */
@Serializable
@JsonClassDiscriminator("type")
sealed interface QueryImpactStopDocument {
    @Serializable
    @SerialName("UNRESOLVED_FLOW")
    data class UnresolvedFlow(val cause: ImpactFlowUnsupportedDocument) : QueryImpactStopDocument

    @Serializable
    @SerialName("UNRESOLVED_NATIVE_READ")
    data class UnresolvedNativeRead(val cause: ImpactNativeReadRejectionDocument) : QueryImpactStopDocument

    @Serializable
    @SerialName("UNRESOLVED_CONTRACT_READ")
    data class UnresolvedContractRead(val cause: ImpactReadContractRejectionDocument) : QueryImpactStopDocument

    @Serializable
    @SerialName("EXECUTION_STOP")
    data class ExecutionStop(val kind: ImpactExecutionStopKindDocument) : QueryImpactStopDocument

    @Serializable
    @SerialName("UNRESOLVED_BOUNDARY")
    data class UnresolvedBoundary(val reason: ImpactBoundaryUnresolvedDocument) : QueryImpactStopDocument

    @Serializable
    @SerialName("UNRESOLVED_PEER_CONTINUATION")
    data class UnresolvedPeerContinuation(val reason: ImpactPeerContinuationReasonDocument) : QueryImpactStopDocument
}

/** One distinct stop and the number of original value paths that end with it. */
@Serializable
data class QueryImpactStopCountDocument(
    val stop: QueryImpactStopDocument,
    @ProtocolIntegerConstraint(minimum = 1) val count: Long,
) {
    init {
        require(count >= 1) { "A stop count names at least one path" }
    }
}

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.TraversalExpansionRemainderDocument
import io.github.amichne.kast.protocol.contract.TraversalPartialExpansionDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class TraversalPartialExpansionCliDocument(
    val subject: String,
    val depth: Int,
    val limitations: List<String>,
    val remainder: TraversalExpansionRemainderCliDocument,
    @SerialName("known_minimum") val knownMinimum: Int,
    val omissions: List<RelationOmissionCliDocument>,
    val scope: TraversalExpansionScopeCliDocument = TraversalExpansionScopeCliDocument.PAGE,
)

@Serializable
enum class TraversalExpansionScopeCliDocument {
    PAGE
}

@Serializable
enum class TraversalExpansionRemainderCliDocument {
    CONTINUATION_RETAINED,
    NOT_EXPLORED,
}

fun TraversalPartialExpansionDocument.toCliDocument() =
    TraversalPartialExpansionCliDocument(
        subject.value,
        depth.value,
        limitations.map { it.name },
        when (remainder) {
            TraversalExpansionRemainderDocument.CONTINUATION_RETAINED ->
                TraversalExpansionRemainderCliDocument.CONTINUATION_RETAINED
            TraversalExpansionRemainderDocument.NOT_EXPLORED -> TraversalExpansionRemainderCliDocument.NOT_EXPLORED
        },
        knownMinimum.value,
        omissions.values.map { it.toCliDocument() },
    )

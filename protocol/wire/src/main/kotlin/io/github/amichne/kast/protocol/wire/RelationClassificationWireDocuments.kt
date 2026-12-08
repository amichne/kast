package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.RelationFactCoverageDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.RelationProvenanceDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
internal enum class RelationProvenanceWireDocument {
    @SerialName("k2-authored-source") K2_AUTHORED_SOURCE,
    @SerialName("k2-generated-source") K2_GENERATED_SOURCE,
    @SerialName("k2-project-library") K2_PROJECT_LIBRARY,
}

@Serializable
internal enum class RelationFactCoverageWireDocument {
    @SerialName("exact-compiler-confirmed") EXACT_COMPILER_CONFIRMED
}

internal fun RelationKindDocument.toRelationWireDocument(): RelationKindWireDocument =
    when (this) {
        RelationKindDocument.REFERENCES -> RelationKindWireDocument.REFERENCES
        RelationKindDocument.CALLERS -> RelationKindWireDocument.CALLERS
        RelationKindDocument.CALLEES -> RelationKindWireDocument.CALLEES
        RelationKindDocument.IMPLEMENTATIONS -> RelationKindWireDocument.IMPLEMENTATIONS
        RelationKindDocument.INHERITORS -> RelationKindWireDocument.INHERITORS
        RelationKindDocument.OVERRIDES -> RelationKindWireDocument.OVERRIDES
        RelationKindDocument.SUPERS -> RelationKindWireDocument.SUPERS
        RelationKindDocument.TYPE_USES -> RelationKindWireDocument.TYPE_USES
    }

internal fun RelationKindWireDocument.toRelationContract(): RelationKindDocument =
    when (this) {
        RelationKindWireDocument.REFERENCES -> RelationKindDocument.REFERENCES
        RelationKindWireDocument.CALLERS -> RelationKindDocument.CALLERS
        RelationKindWireDocument.CALLEES -> RelationKindDocument.CALLEES
        RelationKindWireDocument.IMPLEMENTATIONS -> RelationKindDocument.IMPLEMENTATIONS
        RelationKindWireDocument.INHERITORS -> RelationKindDocument.INHERITORS
        RelationKindWireDocument.OVERRIDES -> RelationKindDocument.OVERRIDES
        RelationKindWireDocument.SUPERS -> RelationKindDocument.SUPERS
        RelationKindWireDocument.TYPE_USES -> RelationKindDocument.TYPE_USES
    }

internal fun RelationProvenanceDocument.toWireDocument(): RelationProvenanceWireDocument =
    when (this) {
        RelationProvenanceDocument.K2_AUTHORED_SOURCE -> RelationProvenanceWireDocument.K2_AUTHORED_SOURCE
        RelationProvenanceDocument.K2_GENERATED_SOURCE -> RelationProvenanceWireDocument.K2_GENERATED_SOURCE
        RelationProvenanceDocument.K2_PROJECT_LIBRARY -> RelationProvenanceWireDocument.K2_PROJECT_LIBRARY
    }

internal fun RelationProvenanceWireDocument.toContract(): RelationProvenanceDocument =
    when (this) {
        RelationProvenanceWireDocument.K2_AUTHORED_SOURCE -> RelationProvenanceDocument.K2_AUTHORED_SOURCE
        RelationProvenanceWireDocument.K2_GENERATED_SOURCE -> RelationProvenanceDocument.K2_GENERATED_SOURCE
        RelationProvenanceWireDocument.K2_PROJECT_LIBRARY -> RelationProvenanceDocument.K2_PROJECT_LIBRARY
    }

internal fun RelationFactCoverageDocument.toWireDocument(): RelationFactCoverageWireDocument =
    when (this) {
        RelationFactCoverageDocument.EXACT_COMPILER_CONFIRMED ->
            RelationFactCoverageWireDocument.EXACT_COMPILER_CONFIRMED
    }

internal fun RelationFactCoverageWireDocument.toContract(): RelationFactCoverageDocument =
    when (this) {
        RelationFactCoverageWireDocument.EXACT_COMPILER_CONFIRMED ->
            RelationFactCoverageDocument.EXACT_COMPILER_CONFIRMED
    }

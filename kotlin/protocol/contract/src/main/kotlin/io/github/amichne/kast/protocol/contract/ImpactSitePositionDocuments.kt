@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/** The unit in which a position's column counts. */
@Serializable
enum class ImpactColumnUnitDocument {
    /** UTF-16 code units from the start of the line, the unit of every source offset. */
    UTF16_CODE_UNIT
}

/** A one-based line and a one-based column in the Host document. */
@Serializable
data class ImpactSourcePositionDocument(
    @ProtocolIntegerConstraint(minimum = 1) val line: Int,
    @ProtocolIntegerConstraint(minimum = 1) val column: Int,
) {
    init {
        require(line >= 1 && column >= 1) { "A source position counts its line and column from 1" }
    }
}

@Serializable
enum class ImpactSitePlacementFailureDocument {
    /** The Host did not place this investigation's sites. */
    NOT_PLACED,
    AUTHORITY_MOVED,
    DOCUMENT_UNAVAILABLE,
    RANGE_OUTSIDE_DOCUMENT,
    HOST_UNAVAILABLE,
    UNEXPECTED_FAILURE,
    PORT_UNCONFIGURED,
    PLACEMENT_MISMATCH,
}

/** Where the Host places a site range, or why it placed none. */
@Serializable
@JsonClassDiscriminator("type")
sealed interface ImpactSitePlacementDocument {
    /** [start] is the range's first code unit; [end] is the position of its exclusive end offset. */
    @Serializable
    @SerialName("PLACED")
    data class Placed(
        val start: ImpactSourcePositionDocument,
        val end: ImpactSourcePositionDocument,
    ) : ImpactSitePlacementDocument {
        @EncodeDefault(EncodeDefault.Mode.ALWAYS)
        @SerialName("column_unit")
        val columnUnit: ImpactColumnUnitDocument = ImpactColumnUnitDocument.UTF16_CODE_UNIT
    }

    @Serializable
    @SerialName("UNPLACED")
    data class Unplaced(val cause: ImpactSitePlacementFailureDocument) : ImpactSitePlacementDocument
}

/**
 * The Host's line and column for one site a path names. The file and UTF-16 range stay the site's identity; the
 * placement is presentation.
 */
@Serializable
data class ImpactSitePositionDocument(
    @Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText,
    val range: ImpactSourceRangeDocument,
    val placement: ImpactSitePlacementDocument,
)

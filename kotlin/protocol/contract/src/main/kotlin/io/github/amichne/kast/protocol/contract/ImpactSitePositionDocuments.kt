@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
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

/** The most UTF-16 code units that one excerpt can state as its bound. */
const val MAX_IMPACT_EXCERPT_LIMIT = 256

enum class ImpactExcerptTextFailure {
    TOO_LONG,
    LINE_BREAK,
}

/** The text of one excerpt: one line of source, at most [MAX_IMPACT_EXCERPT_LIMIT] code units. It can be empty. */
@JvmInline
@Serializable(with = ImpactExcerptTextSerializer::class)
value class ImpactExcerptTextDocument private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<ImpactExcerptTextDocument, ImpactExcerptTextFailure> =
            when {
                raw.length > MAX_IMPACT_EXCERPT_LIMIT -> Refinement.Rejected(ImpactExcerptTextFailure.TOO_LONG)
                '\n' in raw || '\r' in raw -> Refinement.Rejected(ImpactExcerptTextFailure.LINE_BREAK)
                else -> Refinement.Refined(ImpactExcerptTextDocument(raw))
            }
    }
}

internal object ImpactExcerptTextSerializer :
    RefiningStringSerializer<ImpactExcerptTextDocument>(
        serialName = "io.github.amichne.kast.protocol.contract.ImpactExcerptTextDocument",
        minimumLength = 0,
        maximumLength = MAX_IMPACT_EXCERPT_LIMIT,
        pattern = "^[^\\r\\n]*$",
    ) {
    override fun raw(value: ImpactExcerptTextDocument): String = value.value

    override fun refine(raw: String): Refinement<ImpactExcerptTextDocument, *> = ImpactExcerptTextDocument.parse(raw)
}

@Serializable
enum class ImpactExcerptExtentDocument {
    /** The excerpt is all the text of the range. */
    WHOLE,

    /** The range continues past a line break or past the excerpt's limit. */
    CUT,
}

/**
 * The start of a range's text, as the Host read it from the document it places the range in: its first line, at most
 * [limit] UTF-16 code units. The document states the bound with each excerpt.
 */
@Serializable
data class ImpactSourceExcerptDocument(
    val text: ImpactExcerptTextDocument,
    val extent: ImpactExcerptExtentDocument,
    @ProtocolIntegerConstraint(minimum = 1, maximum = 256) val limit: Int,
) {
    init {
        require(limit in 1..MAX_IMPACT_EXCERPT_LIMIT) { "An excerpt limit is between 1 and $MAX_IMPACT_EXCERPT_LIMIT" }
        require(text.value.length <= limit) { "An excerpt holds at most its limit" }
    }

    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    @SerialName("limit_unit")
    val limitUnit: ImpactColumnUnitDocument = ImpactColumnUnitDocument.UTF16_CODE_UNIT
}

@Serializable
enum class ImpactSitePlacementFailureDocument {
    /** The Host did not place this investigation's sites. */
    NOT_PLACED,

    /** The query's work grant ended before the Host read this file. */
    WORK_LIMIT_REACHED,

    /** The query's time grant ended before the Host read this file. */
    TIME_LIMIT_REACHED,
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
    /**
     * [start] is the range's first code unit; [end] is the position of its exclusive end offset. [excerpt] is the start
     * of the range's text.
     */
    @Serializable
    @SerialName("PLACED")
    data class Placed(
        val start: ImpactSourcePositionDocument,
        val end: ImpactSourcePositionDocument,
        val excerpt: ImpactSourceExcerptDocument,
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

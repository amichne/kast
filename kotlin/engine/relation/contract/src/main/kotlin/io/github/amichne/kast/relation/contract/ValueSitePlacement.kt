package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import java.util.Collections

enum class ValueSourcePositionFailure {
    NOT_POSITIVE
}

/**
 * A one-based line and a one-based column in the Host document. The column counts UTF-16 code units from the start of
 * its line, as the document offsets do. A position is presentation: the UTF-16 range stays the site's identity.
 */
@ConsistentCopyVisibility
data class ValueSourcePosition private constructor(val line: Int, val column: Int) {
    companion object {
        fun of(line: Int, column: Int): Refinement<ValueSourcePosition, ValueSourcePositionFailure> =
            if (line >= 1 && column >= 1) Refinement.Refined(ValueSourcePosition(line, column))
            else Refinement.Rejected(ValueSourcePositionFailure.NOT_POSITIVE)
    }
}

/** Where the Host places one range: the positions of its first code unit and of its exclusive end. */
data class ValueSitePlacement(val start: ValueSourcePosition, val end: ValueSourcePosition)

/** The ranges of one file whose positions the Host reads from its document under one read authority. */
class ValueSitePlacementRequest
private constructor(
    val lease: SemanticReadAuthority,
    val file: SymbolDiscoveryFileIdentity,
    val ranges: List<ExactDeclarationTextRange>,
) {
    companion object {
        fun of(
            lease: SemanticReadAuthority,
            file: SymbolDiscoveryFileIdentity,
            ranges: Collection<ExactDeclarationTextRange>,
        ): ValueSitePlacementRequest =
            ValueSitePlacementRequest(
                lease,
                file,
                Collections.unmodifiableList(ranges.distinct().sortedBy { it.startInclusive }),
            )
    }
}

/** Why the Host placed no range of a request. Each cause is final for the request. */
enum class ValueSitePlacementFailure {
    /** The read authority moved, so the document no longer shows the investigated text. */
    AUTHORITY_MOVED,

    /** The Host has no committed document for the file. */
    DOCUMENT_UNAVAILABLE,

    /** A requested range ends past the end of the document. */
    RANGE_OUTSIDE_DOCUMENT,

    /** The Host project or its indexes were not available. */
    HOST_UNAVAILABLE,

    /** The Host failed while it read the document. */
    UNEXPECTED_FAILURE,

    /** This compiler port reads no document. */
    PORT_UNCONFIGURED,

    /** A placed answer did not name each requested range exactly once. */
    PLACEMENT_MISMATCH,
}

sealed interface ValueSitePlacementRead {
    /** Every requested range, each with its position. */
    class Placed private constructor(val placements: Map<ExactDeclarationTextRange, ValueSitePlacement>) :
        ValueSitePlacementRead {
        companion object {
            fun of(
                request: ValueSitePlacementRequest,
                placements: Map<ExactDeclarationTextRange, ValueSitePlacement>,
            ): ValueSitePlacementRead =
                if (placements.keys == request.ranges.toSet())
                    Placed(Collections.unmodifiableMap(LinkedHashMap(placements)))
                else Unplaced(ValueSitePlacementFailure.PLACEMENT_MISMATCH)
        }
    }

    data class Unplaced(val failure: ValueSitePlacementFailure) : ValueSitePlacementRead
}

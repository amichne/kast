package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable

/** One located omission: its workspace file, its half-open UTF-16 range, and the reason that kept it out. */
@Serializable
data class QueryOmissionSampleDocument(
    @Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText,
    val start: ProtocolOffset,
    val end: ProtocolOffset,
    val reason: RelationLimitationDocument,
)

/**
 * The first [LIMIT] located omissions, ordered by file, range and reason. [remaining] counts the retained located
 * omissions that are not listed. A provider keeps at most three locations for one omission, so an omission can have
 * more locations than either count shows. A sample locates an omission; it does not prove what the omission hides.
 */
@Serializable
@ConsistentCopyVisibility
data class QueryOmissionSamplesDocument
private constructor(
    val limit: ProtocolOffset,
    val listed: BoundedProtocolList<QueryOmissionSampleDocument>,
    val remaining: ProtocolOffset,
) {
    init {
        require(limit.value == LIMIT) { "Omission samples state the fixed bound $LIMIT" }
        require(listed.values.size <= LIMIT) { "Omission samples list more than their bound" }
        require(remaining.value == 0 || listed.values.size == LIMIT) { "Omission samples hold back a sample they fit" }
    }

    /** The listed files that no import can read. */
    fun notImported(): List<ProtocolText> =
        listed.values.filter { it.reason == RelationLimitationDocument.SOURCE_NOT_IMPORTED }.map { it.file }.distinct()

    companion object {
        const val LIMIT = 5

        val None: QueryOmissionSamplesDocument = of(emptyList())

        fun of(samples: List<QueryOmissionSampleDocument>): QueryOmissionSamplesDocument {
            val ordered =
                samples
                    .distinct()
                    .sortedWith(
                        compareBy({ it.file.value }, { it.start.value }, { it.end.value }, { it.reason.ordinal })
                    )
            return QueryOmissionSamplesDocument(
                required(ProtocolOffset.parse(LIMIT)),
                required(BoundedProtocolList.create(ordered.take(LIMIT))),
                required(ProtocolOffset.parse(ordered.size - ordered.take(LIMIT).size)),
            )
        }
    }
}

private fun <Value> required(value: Refinement<Value, *>): Value =
    when (value) {
        is Refinement.Refined -> value.value
        is Refinement.Rejected -> error("Omission samples lost their protocol proof: ${value.failure}")
    }

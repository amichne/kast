package io.github.amichne.kast.source.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.source.contract.SourceEntity
import io.github.amichne.kast.source.contract.SourceEntityCount
import io.github.amichne.kast.source.contract.SourceReadContext
import io.github.amichne.kast.source.contract.SourceReadContinuationPort
import io.github.amichne.kast.source.contract.SourceReadContinuationState
import io.github.amichne.kast.source.contract.SourceReadCursorFailure
import io.github.amichne.kast.source.contract.SourceReadCursorProof
import io.github.amichne.kast.source.contract.SourceReadCursorRetentionFailure
import io.github.amichne.kast.source.contract.SourceReadEntityCursor
import io.github.amichne.kast.source.contract.SourceReadLimitation
import io.github.amichne.kast.source.contract.SourceReadPort
import io.github.amichne.kast.source.contract.SourceReadQualification
import io.github.amichne.kast.source.contract.SourceReadRejection
import io.github.amichne.kast.source.contract.SourceReadRequest
import io.github.amichne.kast.source.contract.SourceReadResult
import io.github.amichne.kast.source.contract.SourceRegion
import io.github.amichne.kast.source.contract.SourceRegionKind
import io.github.amichne.kast.source.contract.SourceSelector
import io.github.amichne.kast.source.contract.SourceSnapshot
import io.github.amichne.kast.source.contract.SourceTextIdentity
import io.github.amichne.kast.source.contract.SourceTextProjection
import io.github.amichne.kast.source.contract.SourceTextWithheldReason
import java.nio.charset.StandardCharsets

internal enum class IntellijSourceReadRejection {
    WORKSPACE_ROOT_MISMATCH,
    STALE_GENERATION,
    SOURCE_STATE_MISMATCH,
    SOURCE_UNAVAILABLE,
    DOCUMENT_DIRTY,
    PSI_DOCUMENT_UNCOMMITTED,
    OUTSIDE_SOURCE_SCOPE,
    ANCHOR_NOT_FOUND,
    AMBIGUOUS_ANCHOR,
    COMPILER_ANALYSIS_UNAVAILABLE,
    DECLARATION_MOVED_OR_CHANGED,
    REGION_ABSENT,
    UNSUPPORTED_REQUEST,
    PROVIDER_FAILURE,
    CONTRACT_VIOLATION,
}

internal sealed interface IntellijSourceRegionAccessResult {
    data class Selected(val capture: IntellijSelectedSourceCapture) : IntellijSourceRegionAccessResult

    data class Rejected(val reason: IntellijSourceReadRejection) : IntellijSourceRegionAccessResult
}

internal fun interface IntellijSourceRegionAccess {
    suspend fun select(
        context: SourceReadContext,
        request: SourceReadRequest,
        cursor: IntellijSourceEntityCursor,
    ): IntellijSourceRegionAccessResult
}

/** Typed position in the deterministic matching-entity order. */
internal data class IntellijSourceEntityCursor
internal constructor(
    val startOrdinal: Int,
    internal val evidence: SourceReadEntityCursor = SourceReadEntityCursor.First,
) {
    init {
        require(startOrdinal >= 0)
    }

    constructor(evidence: SourceReadEntityCursor) : this(evidence.startOrdinal, evidence)
}

/** One exact, bounded prefix of the supported structural entity stream. */
internal sealed interface IntellijSourceEntityPage {
    val entities: List<SourceEntity>
    val knownMinimumEntityCount: Int
    val limitations: Set<SourceReadLimitation>
    val nextOrdinal: Int?
    val traversal: io.github.amichne.kast.source.contract.SourceEntityTraversalState?

    data class Complete
    internal constructor(
        override val entities: List<SourceEntity>,
        override val knownMinimumEntityCount: Int,
        override val limitations: Set<SourceReadLimitation>,
    ) : IntellijSourceEntityPage {
        override val nextOrdinal: Int? = null
        override val traversal: io.github.amichne.kast.source.contract.SourceEntityTraversalState? = null
    }

    data class Prefix
    internal constructor(
        override val entities: List<SourceEntity>,
        override val knownMinimumEntityCount: Int,
        override val limitations: Set<SourceReadLimitation>,
        override val nextOrdinal: Int,
        override val traversal: io.github.amichne.kast.source.contract.SourceEntityTraversalState,
    ) : IntellijSourceEntityPage

    data class Rejected internal constructor(val reason: IntellijSourceReadRejection) : IntellijSourceEntityPage {
        override val entities: List<SourceEntity> = emptyList()
        override val knownMinimumEntityCount: Int = 0
        override val limitations: Set<SourceReadLimitation> = emptySet()
        override val nextOrdinal: Int? = null
        override val traversal: io.github.amichne.kast.source.contract.SourceEntityTraversalState? = null
    }

    companion object {
        fun empty(): IntellijSourceEntityPage = Complete(emptyList(), 0, emptySet())
    }
}

/** One selected structural region detached from a single committed-document read. */
internal class IntellijSelectedSourceCapture
private constructor(
    val snapshot: SourceSnapshot,
    val anchorSelector: SourceSelector,
    val regionSelector: SourceSelector,
    val normalizedDocumentText: String,
    val entityPage: IntellijSourceEntityPage,
) {
    companion object {
        fun create(
            snapshot: SourceSnapshot,
            anchorSelector: SourceSelector,
            regionSelector: SourceSelector,
            normalizedDocumentText: String,
            entityPage: IntellijSourceEntityPage = IntellijSourceEntityPage.empty(),
        ): Refinement<IntellijSelectedSourceCapture, IntellijSourceReadRejection> {
            if (
                anchorSelector.snapshot != snapshot ||
                    regionSelector.snapshot != snapshot ||
                    '\r' in normalizedDocumentText ||
                    normalizedDocumentText.length != snapshot.length.value ||
                    SourceTextIdentity.fromNormalizedCommittedText(normalizedDocumentText) != snapshot.textIdentity
            ) {
                return Refinement.Rejected(IntellijSourceReadRejection.CONTRACT_VIOLATION)
            }
            val overlaps =
                anchorSelector.range.startInclusive <= regionSelector.range.endExclusive &&
                    anchorSelector.range.endExclusive >= regionSelector.range.startInclusive
            if (!overlaps) {
                return Refinement.Rejected(IntellijSourceReadRejection.CONTRACT_VIOLATION)
            }
            if (entityPage is IntellijSourceEntityPage.Rejected) {
                return Refinement.Rejected(entityPage.reason)
            }
            if (!entityPage.admittedBy(snapshot, regionSelector)) {
                return Refinement.Rejected(IntellijSourceReadRejection.CONTRACT_VIOLATION)
            }
            return Refinement.Refined(
                IntellijSelectedSourceCapture(
                    snapshot,
                    anchorSelector,
                    regionSelector,
                    normalizedDocumentText,
                    entityPage,
                )
            )
        }
    }
}

/** First native slice: exact symbol anchor to complete committed declaration text. */
internal class IntellijSourceReadPort(
    private val regions: IntellijSourceRegionAccess,
    private val continuations: SourceReadContinuationPort = SourceReadContinuationPort.Cursorless,
) : SourceReadPort {
    override suspend fun read(
        context: SourceReadContext,
        request: SourceReadRequest,
    ): SourceReadResult {
        val cursor =
            when (val admission = continuations.admit(context, request)) {
                is Refinement.Refined -> IntellijSourceEntityCursor(admission.value)
                is Refinement.Rejected -> return rejected(admission.failure)
            }
        val capture =
            when (val result = regions.select(context, request, cursor)) {
                is IntellijSourceRegionAccessResult.Selected -> result.capture
                is IntellijSourceRegionAccessResult.Rejected -> return rejected(result.reason.publicReason())
            }
        if (!cursor.admits(capture)) {
            return rejected(SourceReadRejection.CONTRACT_VIOLATION)
        }
        val regionKind = capture.regionSelector.regionKind() ?: return rejected(SourceReadRejection.CONTRACT_VIOLATION)
        val region =
            when (val admitted = SourceRegion.create(regionKind, capture.regionSelector)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return rejected(SourceReadRejection.CONTRACT_VIOLATION)
            }
        val text =
            when (val projected = capture.projectText(request.text)) {
                is Refinement.Refined -> projected.value
                is Refinement.Rejected -> return rejected(projected.failure)
            }
        val returnedBytes =
            when (text) {
                is SourceTextProjection.Returned -> text.text.toByteArray(StandardCharsets.UTF_8).size.toLong()
                SourceTextProjection.NotRequested,
                is SourceTextProjection.Withheld -> 0L
            }
        val page = capture.entityPage
        val limitations = buildSet {
            addAll(page.limitations)
            if (returnedBytes > request.textByteLimit.value) {
                add(SourceReadLimitation.TEXT_BYTE_LIMIT_REACHED)
            }
        }
            .toMutableSet()
        val projectedText =
            if (returnedBytes > request.textByteLimit.value) {
                SourceTextProjection.Withheld(SourceTextWithheldReason.BYTE_LIMIT_REACHED)
            } else {
                text
            }
        if (limitations.isNotEmpty()) {
            val continuation =
                when (val prepared = prepareContinuation(request, capture, cursor, limitations)) {
                    is Refinement.Refined -> prepared.value
                    is Refinement.Rejected -> return rejected(prepared.failure)
                }
            val qualification =
                when (
                    val admitted =
                        SourceReadQualification.create(
                            knownMinimumEntityCount = sourceEntityCount(page.knownMinimumEntityCount),
                            limitations = limitations,
                            continuation = continuation,
                        )
                ) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> return rejected(SourceReadRejection.CONTRACT_VIOLATION)
                }
            return when (
                val admitted =
                    SourceReadResult.Qualified.create(
                        capture.snapshot,
                        region,
                        page.entities,
                        projectedText,
                        qualification,
                    )
            ) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> rejected(SourceReadRejection.CONTRACT_VIOLATION)
            }
        }
        return when (
            val admitted =
                SourceReadResult.Complete.create(
                    capture.snapshot,
                    region,
                    page.entities,
                    projectedText,
                )
        ) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> rejected(SourceReadRejection.CONTRACT_VIOLATION)
        }
    }

    private fun prepareContinuation(
        request: SourceReadRequest,
        capture: IntellijSelectedSourceCapture,
        cursor: IntellijSourceEntityCursor,
        limitations: MutableSet<SourceReadLimitation>,
    ): Refinement<SourceReadContinuationState, SourceReadRejection> {
        val page = capture.entityPage
        val next = page.nextOrdinal ?: return Refinement.Refined(SourceReadContinuationState.Unavailable)
        val proof =
            when (
                val refined =
                    SourceReadCursorProof.create(
                        request,
                        capture.regionSelector,
                        cursor.evidence,
                        next,
                        checkNotNull(page.traversal),
                    )
            ) {
                is Refinement.Refined -> refined.value
                is Refinement.Rejected ->
                    return when (refined.failure) {
                        SourceReadCursorFailure.NON_ADVANCING ->
                            Refinement.Refined(SourceReadContinuationState.Unavailable)
                        SourceReadCursorFailure.AUTHORITY_MISMATCH,
                        SourceReadCursorFailure.REQUEST_MISMATCH,
                        SourceReadCursorFailure.TRAVERSAL_MISMATCH,
                        SourceReadCursorFailure.ENTITY_STREAM_ABSENT ->
                            Refinement.Rejected(SourceReadRejection.CONTRACT_VIOLATION)
                    }
            }
        return when (val issued = continuations.issue(proof)) {
            is Refinement.Refined -> Refinement.Refined(SourceReadContinuationState.Available(issued.value))
            is Refinement.Rejected ->
                when (issued.failure) {
                    SourceReadCursorRetentionFailure.CAPACITY_EXCEEDED -> {
                        limitations += SourceReadLimitation.RETENTION_LIMIT_REACHED
                        Refinement.Refined(SourceReadContinuationState.Unavailable)
                    }
                    SourceReadCursorRetentionFailure.OWNER_UNAVAILABLE ->
                        Refinement.Rejected(SourceReadRejection.CONTINUATION_UNAVAILABLE)
                    SourceReadCursorRetentionFailure.INVALID_STATE ->
                        Refinement.Rejected(SourceReadRejection.CONTRACT_VIOLATION)
                }
        }
    }
}

private fun IntellijSourceEntityCursor.admits(capture: IntellijSelectedSourceCapture): Boolean =
    when (val current = evidence) {
        SourceReadEntityCursor.First -> true
        is SourceReadEntityCursor.Continued -> current.proof.matches(capture.regionSelector)
    }

private fun SourceSelector.regionKind(): SourceRegionKind? =
    when (this) {
        is SourceSelector.RootRegion -> kind
        is SourceSelector.NestedRegion -> kind
        is SourceSelector.Entity -> null
    }

private fun sourceEntityCount(raw: Int): SourceEntityCount =
    when (val parsed = SourceEntityCount.parse(raw)) {
        is Refinement.Refined -> parsed.value
        is Refinement.Rejected -> error("Non-negative source entity count literal rejected")
    }

private fun rejected(reason: SourceReadRejection): SourceReadResult.Rejected = SourceReadResult.Rejected(reason)

private fun IntellijSourceReadRejection.publicReason(): SourceReadRejection =
    when (this) {
        IntellijSourceReadRejection.WORKSPACE_ROOT_MISMATCH -> SourceReadRejection.WORKSPACE_ROOT_MISMATCH
        IntellijSourceReadRejection.STALE_GENERATION -> SourceReadRejection.STALE_GENERATION
        IntellijSourceReadRejection.SOURCE_STATE_MISMATCH -> SourceReadRejection.SOURCE_STATE_MISMATCH
        IntellijSourceReadRejection.SOURCE_UNAVAILABLE -> SourceReadRejection.SOURCE_UNAVAILABLE
        IntellijSourceReadRejection.DOCUMENT_DIRTY -> SourceReadRejection.DOCUMENT_DIRTY
        IntellijSourceReadRejection.PSI_DOCUMENT_UNCOMMITTED -> SourceReadRejection.PSI_DOCUMENT_UNCOMMITTED
        IntellijSourceReadRejection.OUTSIDE_SOURCE_SCOPE -> SourceReadRejection.OUTSIDE_SOURCE_SCOPE
        IntellijSourceReadRejection.ANCHOR_NOT_FOUND -> SourceReadRejection.ANCHOR_NOT_FOUND
        IntellijSourceReadRejection.AMBIGUOUS_ANCHOR -> SourceReadRejection.AMBIGUOUS_ANCHOR
        IntellijSourceReadRejection.COMPILER_ANALYSIS_UNAVAILABLE -> SourceReadRejection.COMPILER_ANALYSIS_UNAVAILABLE
        IntellijSourceReadRejection.DECLARATION_MOVED_OR_CHANGED -> SourceReadRejection.SOURCE_SELECTOR_STALE
        IntellijSourceReadRejection.REGION_ABSENT -> SourceReadRejection.REGION_ABSENT
        IntellijSourceReadRejection.UNSUPPORTED_REQUEST -> SourceReadRejection.REGION_NOT_APPLICABLE
        IntellijSourceReadRejection.PROVIDER_FAILURE,
        IntellijSourceReadRejection.CONTRACT_VIOLATION -> SourceReadRejection.CONTRACT_VIOLATION
    }

private fun IntellijSourceEntityPage.admittedBy(snapshot: SourceSnapshot, region: SourceSelector): Boolean {
    if (knownMinimumEntityCount < entities.size) return false
    if (entities.any { !it.selector.admittedBy(snapshot, region) }) return false
    if (nextOrdinal == null && SourceReadLimitation.ENTITY_LIMIT_REACHED in limitations) return false
    val frontier = traversal ?: return true
    return frontier.region.snapshot == snapshot && frontier.region.fingerprint == region.fingerprint
}

private fun SourceSelector.admittedBy(snapshot: SourceSnapshot, region: SourceSelector): Boolean =
    this.snapshot == snapshot &&
        range.startInclusive >= region.range.startInclusive &&
        range.endExclusive <= region.range.endExclusive

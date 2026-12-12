package io.github.amichne.kast.workspace.contract

import io.github.amichne.kast.evidence.read.EvidenceRepresentation
import io.github.amichne.kast.kernel.EvidenceGeneration
import io.github.amichne.kast.kernel.Refinement
import java.util.UUID

/** Detached identity, never a capability to find, open, or execute against an IDE. */
@JvmInline
value class IdeReadHostLifetime private constructor(val value: UUID) {
    companion object {
        fun fromBoundary(value: UUID): IdeReadHostLifetime = IdeReadHostLifetime(value)
    }
}

@JvmInline
value class IdeReadEpochRevision private constructor(val value: Long) {
    companion object {
        fun parse(value: Long): Refinement<IdeReadEpochRevision, IdeReadEpochRevisionFailure> =
            if (value > 0) Refinement.Refined(IdeReadEpochRevision(value))
            else Refinement.Rejected(IdeReadEpochRevisionFailure.NOT_POSITIVE)
    }
}

enum class IdeReadEpochRevisionFailure {
    NOT_POSITIVE
}

enum class IdeReadContentView {
    SAVED_PSI_COMMITTED
}

/** Canonical ordering is lexical, even for published generations. The root is compared separately. */
@JvmInline
value class SemanticReadRevisionKey private constructor(private val encoded: String) :
    Comparable<SemanticReadRevisionKey> {
    val length: Int
        get() = encoded.length

    override fun compareTo(other: SemanticReadRevisionKey): Int = encoded.compareTo(other.encoded).compareTo(0)

    override fun toString(): String = "SemanticReadRevisionKey(value=" + "*".repeat(encoded.length) + ")"

    @JvmSynthetic internal fun isLive(): Boolean = encoded.startsWith("live-ide-v")

    @EvidenceRepresentation @JvmSynthetic internal fun text(): String = encoded

    companion object {
        fun published(generation: EvidenceGeneration) = SemanticReadRevisionKey(generation.encoded().toString())

        fun live(version: Int, host: IdeReadHostLifetime, epoch: IdeReadEpochRevision, view: IdeReadContentView) =
            SemanticReadRevisionKey("live-ide-v$version:${host.value}:${epoch.value}:${view.name}")
    }
}

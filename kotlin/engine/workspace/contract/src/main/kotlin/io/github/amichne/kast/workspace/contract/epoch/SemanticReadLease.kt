package io.github.amichne.kast.workspace.contract

import io.github.amichne.kast.evidence.read.NormalizedReadRoot
import io.github.amichne.kast.evidence.read.ReadRootFailure
import io.github.amichne.kast.kernel.EvidenceGeneration
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

enum class CanonicalWorkspaceRootFailure {
    NOT_ABSOLUTE,
    NOT_NORMALIZED,
}

/** Detached identity of the exact canonical workspace root admitted by a physical workspace adapter. */
@JvmInline
value class CanonicalWorkspaceRoot private constructor(val readRoot: NormalizedReadRoot) {
    val value: String
        get() = readRoot.spelling

    override fun toString(): String = "CanonicalWorkspaceRoot(value=$value)"

    companion object {
        /**
         * Proof transition: `Path -> Refinement<CanonicalWorkspaceRoot, CanonicalWorkspaceRootFailure>`.
         *
         * Establishes that the already physically canonicalized adapter path is absolute and lexically normalized
         * before retaining it as detached text. [CanonicalWorkspaceRootFailure] is the closed expected failure. Raw
         * root text may be extracted only at a physical workspace adapter boundary.
         */
        fun fromCanonicalPath(path: Path): Refinement<CanonicalWorkspaceRoot, CanonicalWorkspaceRootFailure> =
            when (val root = NormalizedReadRoot.fromPath(path)) {
                is Refinement.Refined -> Refinement.Refined(CanonicalWorkspaceRoot(root.value))
                is Refinement.Rejected ->
                    Refinement.Rejected(
                        when (root.failure) {
                            ReadRootFailure.NOT_ABSOLUTE -> CanonicalWorkspaceRootFailure.NOT_ABSOLUTE
                            ReadRootFailure.NOT_NORMALIZED -> CanonicalWorkspaceRootFailure.NOT_NORMALIZED
                        }
                    )
            }
    }
}

/**
 * Detached proof that a semantic read was admitted for one exact canonical root and one published evidence generation.
 */
data class SemanticReadLease(
    override val workspaceRoot: CanonicalWorkspaceRoot,
    val generation: EvidenceGeneration,
) : SemanticReadAuthority {
    override val identity: SemanticReadIdentity = SemanticReadIdentity.Published(this)
}

/**
 * Exact in-process serialization boundary shared by source invalidation and workspace publication.
 *
 * The capability is deliberately concrete and identity-bearing: participants that must exclude one another receive the
 * same instance rather than independently synchronizing on unrelated objects.
 */
class WorkspacePublicationSerialization {
    fun <Value> serialized(operation: () -> Value): Value =
        synchronized(this) {
            operation()
        }
}

/** Closed result of attempting an effect while one semantic lease remains current. */
sealed interface SemanticReadLeaseUse<out Value> {
    data class Completed<Value>(val value: Value) : SemanticReadLeaseUse<Value>

    data object Moved : SemanticReadLeaseUse<Nothing>
}

/** Guard that serializes one effect with workspace invalidation for an exact read lease. */
interface SemanticReadLeaseGuard {
    /**
     * Proof transition: `(SemanticReadLease, () -> Value) -> SemanticReadLeaseUse<Value>`.
     *
     * A completed result establishes that [operation] ran while the exact canonical root and evidence generation
     * remained the coordinator's current ready publication. [Moved] proves the operation did not run. Raw lifecycle
     * state remains inside the workspace coordinator.
     */
    fun <Value> whileCurrent(
        expected: SemanticReadLease,
        operation: () -> Value,
    ): SemanticReadLeaseUse<Value>
}

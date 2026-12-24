package io.github.amichne.kast.diagnostic.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalSourceRoot
import io.github.amichne.kast.workspace.contract.ImportedSourceRoots
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
import io.github.amichne.kast.workspace.contract.UnimportedSourceRoots
import java.nio.file.InvalidPathException
import java.nio.file.Path

/** A requested file or directory, not yet proof of source membership or completeness. */
class DiagnosticScopeQuery
private constructor(
    val lease: SemanticReadAuthority,
    val path: Path,
) {
    companion object {
        fun parse(
            lease: SemanticReadAuthority,
            raw: String,
        ): Refinement<DiagnosticScopeQuery, DiagnosticScopeResolutionFailure> {
            val parsed =
                try {
                    Path.of(raw)
                } catch (_: InvalidPathException) {
                    return Refinement.Rejected(DiagnosticScopeResolutionFailure.INVALID_SCOPE)
                }
            val root = Path.of(lease.workspaceRoot.value)
            val path = if (parsed.isAbsolute) parsed else root.resolve(parsed).normalize()
            if (raw.isBlank() || path.normalize() != path || !path.startsWith(root)) {
                return Refinement.Rejected(DiagnosticScopeResolutionFailure.INVALID_SCOPE)
            }
            return Refinement.Refined(DiagnosticScopeQuery(lease, path))
        }
    }
}

enum class DiagnosticScopeResolutionFailure {
    INVALID_SCOPE,
    EMPTY,
    /** Nothing exists at the requested path. */
    ABSENT,
    LIMIT_EXCEEDED,
    UNAVAILABLE,
    WORKSPACE_NOT_READY,
}

/** Whether the IDE imported every owned source root of the workspace that holds source. */
sealed interface DiagnosticSourceCoverage {
    /** Each source root is imported; [proof] is the evidence of the check. */
    data class Imported(val proof: ImportedSourceRoots) : DiagnosticSourceCoverage

    /** [roots] names each root whose source no index and no compiler analysis can reach. */
    data class NotImported(val roots: UnimportedSourceRoots) : DiagnosticSourceCoverage

    /** The roots that a page reports: none for a covered workspace. */
    fun unimportedRoots(): List<CanonicalSourceRoot> =
        when (this) {
            is Imported -> emptyList()
            is NotImported -> roots.roots.map { it.sourceRoot }.distinct()
        }
}

/**
 * The coverage that each diagnostic answer rests on. A path selects the files that a check reads, but a declaration
 * outside the path can decide a finding inside it: a new subclass makes a `when` over a sealed type not exhaustive. So
 * this check takes no path, and a caller cannot make it narrower.
 */
fun interface DiagnosticScopeCoverage {
    suspend fun cover(): DiagnosticSourceCoverage
}

/**
 * Resolves source membership under the same semantic lease; never imports or refreshes.
 *
 * The result lists the files under the path of [DiagnosticScopeQuery], so the caller first proves with
 * [DiagnosticScopeCoverage] that every source root of the workspace was imported.
 */
fun interface DiagnosticScopeResolver {
    suspend fun resolve(
        query: DiagnosticScopeQuery,
        imported: ImportedSourceRoots,
    ): Refinement<DiagnosticScope, DiagnosticScopeResolutionFailure>
}

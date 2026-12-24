package io.github.amichne.kast.diagnostic.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalSourceRoot
import io.github.amichne.kast.workspace.contract.ImportedSourceRoots
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority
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

/** Whether the file index holds every owned source root that holds source inside one diagnostic scope. */
sealed interface DiagnosticSourceCoverage {
    /** The index covers the scope; [proof] is the evidence of the check. */
    data class Imported(val proof: ImportedSourceRoots) : DiagnosticSourceCoverage

    /** [roots] names, in path order, each root inside the scope whose source no enumeration can reach. */
    data class NotImported(val roots: List<CanonicalSourceRoot>) : DiagnosticSourceCoverage

    /** The roots that a page reports: none for a covered scope. */
    fun unimportedRoots(): List<CanonicalSourceRoot> =
        when (this) {
            is Imported -> emptyList()
            is NotImported -> roots
        }
}

/**
 * What an exhausted enumeration of one scope still leaves out. The enumeration reads the file index, which holds no
 * file of a source root that the IDE never imported. The sources that the completeness of a scan rests on are the
 * authored source roots under the path of its [DiagnosticScopeQuery].
 */
fun interface DiagnosticScopeCoverage {
    suspend fun cover(query: DiagnosticScopeQuery): DiagnosticSourceCoverage
}

/**
 * Resolves source membership under the same semantic lease; never imports or refreshes.
 *
 * The result lists the files under the path of [DiagnosticScopeQuery], so the caller first proves with
 * [DiagnosticScopeCoverage] that the source roots under that path were imported.
 */
fun interface DiagnosticScopeResolver {
    suspend fun resolve(
        query: DiagnosticScopeQuery,
        imported: ImportedSourceRoots,
    ): Refinement<DiagnosticScope, DiagnosticScopeResolutionFailure>
}

package io.github.amichne.kast.diagnostic.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalSourceRoot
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

/**
 * What an exhausted enumeration of one scope still leaves out. The enumeration reads the file index, which holds no
 * file of a source root that the IDE never imported.
 */
fun interface DiagnosticScopeCoverage {
    /** Each such root that holds source inside [query], in path order; none when the index covers the scope. */
    suspend fun unimportedRoots(query: DiagnosticScopeQuery): List<CanonicalSourceRoot>
}

/** Resolves source membership under the same semantic lease; never imports or refreshes. */
fun interface DiagnosticScopeResolver {
    suspend fun resolve(query: DiagnosticScopeQuery): Refinement<DiagnosticScope, DiagnosticScopeResolutionFailure>
}

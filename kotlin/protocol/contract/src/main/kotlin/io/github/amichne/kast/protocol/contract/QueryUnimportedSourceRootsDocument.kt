package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable

/** Why an unimported source root rejection cannot name its roots. */
enum class QueryUnimportedSourceRootsFailure {
    NO_ROOTS,
    ROOT_NOT_RELATIVE,
    WORKSPACE_NOT_ABSOLUTE,
    TEXT_BLANK,
    TEXT_TOO_LONG,
}

/**
 * Which owned source roots hold source that the IDE model never imported, and the workspace whose Host must import
 * again. Each root is relative to [workspace], `/`-separated, in imported-model order; at least one is named.
 */
@Serializable
@ConsistentCopyVisibility
data class QueryUnimportedSourceRootsDocument
private constructor(val workspace: ProtocolText, val roots: List<ProtocolText>) {
    /** Stops the Host of [workspace], after which the next request imports it again. Pastes into a POSIX shell. */
    val recoveryCommand: String
        get() = "kast stop --workspace ${shellWord(workspace.value)}"

    companion object {
        /**
         * Proof transition: `(String, List<String>) -> Refinement<QueryUnimportedSourceRootsDocument, ...>`.
         *
         * Establishes an absolute workspace and at least one non-blank relative root. Raw text may be extracted only by
         * a physical workspace adapter or the wire boundary.
         */
        fun of(
            workspace: String,
            roots: List<String>,
        ): Refinement<QueryUnimportedSourceRootsDocument, QueryUnimportedSourceRootsFailure> =
            when {
                !workspace.startsWith("/") ->
                    Refinement.Rejected(QueryUnimportedSourceRootsFailure.WORKSPACE_NOT_ABSOLUTE)
                roots.isEmpty() -> Refinement.Rejected(QueryUnimportedSourceRootsFailure.NO_ROOTS)
                roots.any(::escapesWorkspace) ->
                    Refinement.Rejected(QueryUnimportedSourceRootsFailure.ROOT_NOT_RELATIVE)
                else -> admitted(listOf(workspace) + roots)
            }

        private fun escapesWorkspace(root: String): Boolean = root.startsWith("/") || root.split('/').contains("..")

        private fun admitted(
            text: List<String>
        ): Refinement<QueryUnimportedSourceRootsDocument, QueryUnimportedSourceRootsFailure> {
            val atoms = text.map { raw ->
                when (val parsed = ProtocolText.parse(raw)) {
                    is Refinement.Refined -> parsed.value
                    is Refinement.Rejected -> return Refinement.Rejected(parsed.failure.unimportedRootFailure())
                }
            }
            return Refinement.Refined(QueryUnimportedSourceRootsDocument(atoms.first(), atoms.drop(1)))
        }

        private fun ProtocolTextFailure.unimportedRootFailure(): QueryUnimportedSourceRootsFailure =
            when (this) {
                ProtocolTextFailure.BLANK -> QueryUnimportedSourceRootsFailure.TEXT_BLANK
                ProtocolTextFailure.TOO_LONG -> QueryUnimportedSourceRootsFailure.TEXT_TOO_LONG
            }
    }
}

private val plainShellWord = Regex("[A-Za-z0-9_./:@%+=-]+")

private fun shellWord(value: String): String =
    if (plainShellWord.matches(value)) value else "'" + value.replace("'", "'\\''") + "'"

/** Why an execution rejection and its evidence do not belong together. */
enum class QueryExecutionRejectionEvidenceFailure {
    SOURCE_ROOTS_REQUIRED,
    SOURCE_ROOTS_UNEXPECTED,
}

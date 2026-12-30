package io.github.amichne.kast.diagnostic.intellij.inspection

/** The computed edit of one finding. [finding] is its place in the findings of the file. */
internal data class ProposedCleanup(val finding: Int, val rule: String, val edit: TextEdit)

internal enum class CleanupDecision {
    APPLIED,
    OVERLAPS,
    BREAKS_COMPILATION,
}

/**
 * Decides which edits can stand together in one file.
 *
 * All edits that do not overlap are tried first. If the file then has a compiler error, each inspection is added alone,
 * and one that causes an error stays out with all its edits. Every accepted text compiled as a whole.
 */
internal fun selectCleanups(
    proposed: List<ProposedCleanup>,
    compiles: (List<TextEdit>) -> Boolean,
): Map<ProposedCleanup, CleanupDecision> {
    val together = proposed.withoutOverlap(accepted = emptyList())
    if (together.isEmpty() || compiles(together.map { it.edit })) return decisions(proposed, together, emptySet())
    val accepted = mutableListOf<ProposedCleanup>()
    val breaking = mutableSetOf<String>()
    for ((rule, edits) in proposed.groupBy { it.rule }) {
        val candidates = edits.withoutOverlap(accepted)
        when {
            candidates.isEmpty() -> Unit
            compiles((accepted + candidates).map { it.edit }) -> accepted += candidates
            else -> breaking += rule
        }
    }
    return decisions(proposed, accepted, breaking)
}

private fun decisions(
    proposed: List<ProposedCleanup>,
    accepted: List<ProposedCleanup>,
    breaking: Set<String>,
): Map<ProposedCleanup, CleanupDecision> = proposed.associateWith { cleanup ->
    when {
        cleanup in accepted -> CleanupDecision.APPLIED
        cleanup.rule in breaking -> CleanupDecision.BREAKS_COMPILATION
        else -> CleanupDecision.OVERLAPS
    }
}

/** The first edit in the file wins, which gives one result for one source. */
private fun List<ProposedCleanup>.withoutOverlap(accepted: List<ProposedCleanup>): List<ProposedCleanup> =
    sortedWith(compareBy({ it.edit.start }, { it.edit.end }, { it.finding })).fold(emptyList()) { kept, next ->
        if ((accepted + kept).any { it.edit.conflictsWith(next.edit) }) kept else kept + next
    }

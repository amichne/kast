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
 * All edits that do not overlap are tried first. If the file then has a compiler error, the edits of each inspection
 * are added in smaller groups until each edit that causes an error stands alone. Every accepted text compiled as a
 * whole.
 */
internal fun selectCleanups(
    proposed: List<ProposedCleanup>,
    compiles: (List<TextEdit>) -> Boolean,
): Map<ProposedCleanup, CleanupDecision> {
    val nothing = CleanupSelection(accepted = emptyList(), breaking = emptySet())
    val together = proposed.withoutOverlap(accepted = emptyList())
    val selection =
        if (together.isEmpty() || compiles(together.map { it.edit })) nothing.copy(accepted = together)
        else proposed.groupBy { it.rule }.values.fold(nothing) { selection, edits -> selection.add(edits, compiles) }
    return proposed.associateWith(selection::decision)
}

private data class CleanupSelection(val accepted: List<ProposedCleanup>, val breaking: Set<ProposedCleanup>) {
    /** Each step hands fewer edits to the next one, so the search ends. */
    fun add(edits: List<ProposedCleanup>, compiles: (List<TextEdit>) -> Boolean): CleanupSelection {
        val candidates = edits.withoutOverlap(accepted)
        val half = candidates.take(candidates.size / 2)
        return when {
            candidates.isEmpty() -> this
            compiles((accepted + candidates).map { it.edit }) -> copy(accepted = accepted + candidates)
            // Without this edit, one that it overlaps can have its place.
            half.isEmpty() -> copy(breaking = breaking + candidates).add(edits - candidates.toSet(), compiles)
            else -> add(half, compiles).add(edits - half.toSet(), compiles)
        }
    }

    fun decision(cleanup: ProposedCleanup): CleanupDecision =
        when (cleanup) {
            in accepted -> CleanupDecision.APPLIED
            in breaking -> CleanupDecision.BREAKS_COMPILATION
            else -> CleanupDecision.OVERLAPS
        }
}

/** The first edit in the file wins, which gives one result for one source. */
private fun List<ProposedCleanup>.withoutOverlap(accepted: List<ProposedCleanup>): List<ProposedCleanup> =
    sortedWith(compareBy({ it.edit.start }, { it.edit.end }, { it.finding })).fold(emptyList()) { kept, next ->
        if ((accepted + kept).any { it.edit.conflictsWith(next.edit) }) kept else kept + next
    }

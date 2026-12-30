package io.github.amichne.kast.diagnostic.intellij.inspection

/** Replaces the characters from [start] up to [end] of one text with [replacement]. */
internal data class TextEdit(val start: Int, val end: Int, val replacement: String) {
    /**
     * True if both edits cannot stand in one text. Two removals can meet at one offset. An insertion at the border of
     * another edit has no defined order, so it conflicts. Two equal edits are one edit.
     */
    fun conflictsWith(other: TextEdit): Boolean =
        when {
            this == other -> false
            start == end || other.start == other.end -> start <= other.end && other.start <= end
            else -> start < other.end && other.start < end
        }
}

internal sealed interface TextDifference {
    data object None : TextDifference

    data class Replaced(val edit: TextEdit) : TextDifference
}

/** The one smallest replacement that makes [after] of [before]. */
internal fun textDifference(before: String, after: String): TextDifference {
    if (before == after) return TextDifference.None
    val prefix = before.commonPrefixWith(after).length
    val suffix = before.drop(prefix).commonSuffixWith(after.drop(prefix)).length
    return TextDifference.Replaced(
        TextEdit(prefix, before.length - suffix, after.substring(prefix, after.length - suffix))
    )
}

/** Each edit has offsets of the text before the change, so the last one is applied first. */
internal fun String.withEdits(edits: Collection<TextEdit>): String =
    edits
        .distinct()
        .sortedByDescending { it.start }
        .fold(this) { text, edit -> text.replaceRange(edit.start, edit.end, edit.replacement) }

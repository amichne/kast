package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.SourceTextMutation
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange

/** Offsets refer to the same source. Check the entire set before constructing the resulting text once. */
internal fun renderExistingSource(
    source: String,
    mutations: List<SourceTextMutation>,
): Refinement<String, MutationAdmissionFailure> {
    val edits = ArrayList<SourceEdit>(mutations.size)
    for (mutation in mutations) {
        val edit =
            when (mutation) {
                is SourceTextMutation.CreateFile ->
                    return Refinement.Rejected(MutationAdmissionFailure.MUTATION_KIND_MISMATCH)
                is SourceTextMutation.InsertAfterDeclaration -> AfterDeclaration(mutation)
                is SourceTextMutation.InsertIntoClassBody -> InsideClass(mutation)
                is SourceTextMutation.Replace ->
                    Replacement(mutation.range, mutation.expected.value, mutation.replacement.value)
                is SourceTextMutation.ReplaceDeclaration ->
                    Replacement(mutation.range, mutation.expected.value, mutation.replacement.value)
                is SourceTextMutation.ReplaceBody ->
                    Replacement(mutation.range, mutation.expected.value, mutation.replacement.value)
            }
        edits.add(edit)
    }
    edits.sortBy(SourceEdit::start)
    if (edits.overlap()) return Refinement.Rejected(MutationAdmissionFailure.MUTATION_OVERLAP)
    if (edits.any { !it.within(source.length) }) {
        return Refinement.Rejected(MutationAdmissionFailure.MUTATION_OUT_OF_BOUNDS)
    }
    if (edits.any { !it.matches(source) }) {
        return Refinement.Rejected(MutationAdmissionFailure.MUTATION_PREIMAGE_MISMATCH)
    }
    return Refinement.Refined(edits.render(source))
}

private fun List<SourceEdit>.overlap(): Boolean {
    for (index in 1 until size) {
        val prior = get(index - 1)
        val start = get(index).start
        if (prior.start == start || prior.end > start) return true
    }
    return false
}

private fun List<SourceEdit>.render(source: String): String =
    buildString(source.length) {
        var next = 0
        for (edit in this@render) {
            append(source, next, edit.start)
            edit.appendTo(this)
            next = edit.end
        }
        append(source, next, source.length)
    }

private sealed interface SourceEdit {
    val start: Int
    val end: Int

    fun within(length: Int): Boolean = start >= 0 && end >= start && end <= length

    fun matches(source: String): Boolean

    fun appendTo(output: StringBuilder)
}

private class AfterDeclaration(private val edit: SourceTextMutation.InsertAfterDeclaration) : SourceEdit {
    override val start = edit.anchor.endExclusive
    override val end = start

    override fun matches(source: String): Boolean = true

    override fun appendTo(output: StringBuilder) {
        output.append("\n\n").append(edit.declaration.value)
    }
}

private class InsideClass(private val edit: SourceTextMutation.InsertIntoClassBody) : SourceEdit {
    override val start = edit.anchor.endExclusive - 1
    override val end = start

    override fun matches(source: String): Boolean = source.getOrNull(start) == '}'

    override fun appendTo(output: StringBuilder) {
        output.append("\n    ").append(edit.declaration.value).append('\n')
    }
}

private class Replacement(
    range: ExactDeclarationTextRange,
    private val expected: String,
    private val replacement: String,
) : SourceEdit {
    override val start = range.startInclusive
    override val end = range.endExclusive

    override fun matches(source: String): Boolean = end - start == expected.length && source.startsWith(expected, start)

    override fun appendTo(output: StringBuilder) {
        output.append(replacement)
    }
}

package io.github.amichne.kast.change.contract.replacement

import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange

/** The new text of the call at [call]. */
data class CallRewrite(val call: ExactDeclarationTextRange, val pieces: List<ReplacementPiece>)

/** Where a place of one text is in the other text. */
sealed interface CounterpartOffset {
    data class At(val offset: Int) : CounterpartOffset

    /** The other text has no such place: a change removed it or wrote it. */
    data object Absent : CounterpartOffset
}

/** Where a part of the original text is in the new one. */
sealed interface CounterpartRange {
    data class At(val start: Int, val end: Int) : CounterpartRange

    /** The new text does not hold this part. */
    data object Absent : CounterpartRange
}

/** The text of one file with a set of changes, and the place of each kept character in both texts. */
class RewrittenSource
private constructor(
    val text: String,
    private val kept: List<KeptText>,
    private val calls: Map<ExactDeclarationTextRange, IntRange>,
) {
    fun originalOffset(rewritten: Int): CounterpartOffset =
        kept
            .firstOrNull { rewritten in it.rewrittenStart until it.rewrittenStart + it.length }
            ?.let { CounterpartOffset.At(it.originalStart + rewritten - it.rewrittenStart) } ?: CounterpartOffset.Absent

    /**
     * Where the text between [start] and [end] is in the new text. It can hold changed calls, and also start or end
     * with one. A changed call itself has no counterpart, because the change writes it.
     */
    fun rewrittenRange(start: Int, end: Int): CounterpartRange =
        if (start >= end || calls.keys.any { it.startInclusive == start && it.endExclusive == end })
            CounterpartRange.Absent
        else
            when (val first = rewrittenStart(start, end)) {
                CounterpartOffset.Absent -> CounterpartRange.Absent
                is CounterpartOffset.At ->
                    when (val last = rewrittenLast(start, end)) {
                        CounterpartOffset.Absent -> CounterpartRange.Absent
                        is CounterpartOffset.At -> CounterpartRange.At(first.offset, last.offset + 1)
                    }
            }

    private fun rewrittenStart(start: Int, end: Int): CounterpartOffset =
        calls.entries
            .firstOrNull { it.key.startInclusive == start && it.key.endExclusive <= end }
            ?.let { CounterpartOffset.At(it.value.first) } ?: rewrittenOffset(start)

    private fun rewrittenLast(start: Int, end: Int): CounterpartOffset =
        calls.entries
            .firstOrNull { it.key.endExclusive == end && start <= it.key.startInclusive }
            ?.let { CounterpartOffset.At(it.value.last) } ?: rewrittenOffset(end - 1)

    private fun rewrittenOffset(original: Int): CounterpartOffset =
        kept
            .firstOrNull { original in it.originalStart until it.originalStart + it.length }
            ?.let { CounterpartOffset.At(it.rewrittenStart + original - it.originalStart) } ?: CounterpartOffset.Absent

    /** The offsets of the new text of a changed call. */
    fun rewrittenCall(rewrite: CallRewrite): IntRange = calls.getValue(rewrite.call)

    fun rewrittenText(rewrite: CallRewrite): String = text.substring(rewrittenCall(rewrite))

    private data class KeptText(val originalStart: Int, val rewrittenStart: Int, val length: Int)

    /** Copies the original text and writes each outer change before the changes inside its kept parts. */
    private class Composition(private val original: String, private val rewrites: List<CallRewrite>) {
        private val text = StringBuilder()
        private val kept = mutableListOf<KeptText>()
        private val calls = mutableMapOf<ExactDeclarationTextRange, IntRange>()

        fun compose(): RewrittenSource {
            copy(0, original.length, rewrites.sortedWith(outermostFirst))
            check(calls.size == rewrites.size) { "Each change of a file has its own place in the new text" }
            return RewrittenSource(text.toString(), kept.toList(), calls.toMap())
        }

        private fun copy(start: Int, end: Int, inside: List<CallRewrite>) {
            var position = start
            var remaining = inside.filter { start <= it.call.startInclusive && it.call.endExclusive <= end }
            while (remaining.isNotEmpty()) {
                val next = remaining.first()
                keep(position, next.call.startInclusive)
                write(next, remaining.drop(1))
                position = next.call.endExclusive
                remaining = remaining.filter { it.call.startInclusive >= position }
            }
            keep(position, end)
        }

        private fun write(rewrite: CallRewrite, others: List<CallRewrite>) {
            val start = text.length
            for (piece in rewrite.pieces) {
                when (piece) {
                    is ReplacementPiece.Written -> text.append(piece.text)
                    is ReplacementPiece.Kept -> copy(piece.range.startInclusive, piece.range.endExclusive, others)
                }
            }
            calls[rewrite.call] = start until text.length
        }

        private fun keep(start: Int, end: Int) {
            if (start == end) return
            kept += KeptText(start, text.length, end - start)
            text.append(original, start, end)
        }
    }

    companion object {
        private val outermostFirst =
            compareBy<CallRewrite> { it.call.startInclusive }.thenByDescending { it.call.endExclusive }

        /**
         * [rewrites] are calls of one parsed file, so two of them are apart or one is inside an argument of the other.
         */
        fun compose(original: String, rewrites: List<CallRewrite>): RewrittenSource =
            Composition(original, rewrites).compose()
    }
}

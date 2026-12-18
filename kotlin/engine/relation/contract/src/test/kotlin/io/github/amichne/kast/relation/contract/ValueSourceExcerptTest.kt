package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** An excerpt is the first line of a range's text, bounded, and says whether it holds all of the range. */
class ValueSourceExcerptTest {
    private val document = "val result = load(id)\n    .mapError { it.length }\n"

    @Test
    fun `a one-line range is excerpted whole`() {
        assertEquals(Refinement.Refined(Pair("load(id)", ValueSourceExcerptExtent.WHOLE)), excerpt(13, 21))
    }

    @Test
    fun `a range across a line break keeps its first line and is cut`() {
        assertEquals(Refinement.Refined(Pair("load(id)", ValueSourceExcerptExtent.CUT)), excerpt(13, 47))
    }

    @Test
    fun `a long range keeps the bound and is cut`() {
        val long = "x".repeat(ValueSourceExcerpt.LIMIT + 20)
        val read = ValueSourceExcerpt.of(long, range(0, long.length))
        assertEquals(
            Refinement.Refined(Pair("x".repeat(ValueSourceExcerpt.LIMIT), ValueSourceExcerptExtent.CUT)),
            read.view(),
        )
    }

    @Test
    fun `a cut never splits a surrogate pair`() {
        val text = "a".repeat(ValueSourceExcerpt.LIMIT - 1) + "\uD83D\uDE00" + "b"
        val read = ValueSourceExcerpt.of(text, range(0, text.length))
        assertEquals(
            Refinement.Refined(Pair("a".repeat(ValueSourceExcerpt.LIMIT - 1), ValueSourceExcerptExtent.CUT)),
            read.view(),
        )
    }

    @Test
    fun `a range past the end of the text has no excerpt`() {
        assertEquals(
            Refinement.Rejected(ValueSourceExcerptFailure.RANGE_OUTSIDE_TEXT),
            ValueSourceExcerpt.of(document, range(13, document.length + 1)),
        )
    }

    private fun excerpt(start: Int, end: Int) = ValueSourceExcerpt.of(document, range(start, end)).view()

    private fun Refinement<ValueSourceExcerpt, ValueSourceExcerptFailure>.view() =
        when (this) {
            is Refinement.Refined -> Refinement.Refined(Pair(value.text, value.extent))
            is Refinement.Rejected -> this
        }

    private fun range(start: Int, end: Int): ExactDeclarationTextRange =
        when (val range = ExactDeclarationTextRange.parse(start, end)) {
            is Refinement.Refined -> range.value
            is Refinement.Rejected -> error("Fixture range rejected: ${range.failure}")
        }
}

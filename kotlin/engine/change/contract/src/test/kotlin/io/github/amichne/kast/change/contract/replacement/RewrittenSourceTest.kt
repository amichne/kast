package io.github.amichne.kast.change.contract.replacement

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class RewrittenSourceTest {
    private val outer = "legacyFetch(legacyFetch(a, null), null)"
    private val source = "val value = $outer // end"

    @Test
    fun `a change holds the change inside its argument`() {
        val calls =
            listOf(
                source.legacyCall(outer, "legacyFetch(a, null)").let { call ->
                    call.copy(
                        arguments = listOf(call.arguments[0], call.arguments[1].copy(form = ArgumentForm.NULL_LITERAL))
                    )
                },
                source.legacyCall("legacyFetch(a, null)", "a"),
            )
        val rewrites = calls.map { rewrite(it, NameSpelling.SHORT) }
        val rewritten = RewrittenSource.compose(source, rewrites)
        assertEquals("val value = fetch(FetchKey(fetch(FetchKey(a)))) // end", rewritten.text)
        assertEquals("fetch(FetchKey(fetch(FetchKey(a))))", rewritten.rewrittenText(rewrites[0]))
        assertEquals("fetch(FetchKey(a))", rewritten.rewrittenText(rewrites[1]))
    }

    @Test
    fun `each kept part has its place in both texts, and a written one has none`() {
        val call = "legacyFetch(a, null)"
        val rewritten =
            RewrittenSource.compose(source, listOf(rewrite(source.legacyCall(call, "a"), NameSpelling.QUALIFIED)))
        val changed = "api.fetch(api.FetchKey(a))"
        assertEquals("val value = legacyFetch($changed, null) // end", rewritten.text)
        val outer = "legacyFetch($changed, null)"
        val inArgument = source.indexOf("(a,") + 1 to rewritten.text.indexOf("(a)") + 1
        assertEquals(place(rewritten.text, "val value"), rewritten.rewrittenRange(source, "val value"))
        assertEquals(place(rewritten.text, outer), rewritten.rewrittenRange(source, "legacyFetch($call, null)"))
        assertEquals(place(rewritten.text, "$changed, null"), rewritten.rewrittenRange(source, "$call, null"))
        assertEquals(place(rewritten.text, "($changed"), rewritten.rewrittenRange(source, "($call"))
        assertEquals(
            CounterpartRange.At(inArgument.second, inArgument.second + 1),
            rewritten.rewrittenRange(inArgument.first, inArgument.first + 1),
        )
        assertEquals(CounterpartOffset.At(inArgument.first), rewritten.originalOffset(inArgument.second))
        assertEquals(CounterpartRange.Absent, rewritten.rewrittenRange(source, call))
        assertEquals(CounterpartRange.Absent, rewritten.rewrittenRange(source, "legacyFetch(a"))
        assertEquals(CounterpartRange.Absent, rewritten.rewrittenRange(3, 3))
        assertEquals(CounterpartOffset.Absent, rewritten.originalOffset(rewritten.text.indexOf("api.fetch")))
    }

    private fun RewrittenSource.rewrittenRange(source: String, text: String): CounterpartRange =
        rewrittenRange(source.indexOf(text), source.indexOf(text) + text.length)

    private fun place(source: String, text: String): CounterpartRange =
        CounterpartRange.At(source.indexOf(text), source.indexOf(text) + text.length)

    private fun rewrite(call: ObservedCall, spelling: NameSpelling) =
        CallRewrite(
            call.expression,
            fetchReplacement.eligible(call).pieces(ReplacementSpelling(spelling, spelling)),
        )
}

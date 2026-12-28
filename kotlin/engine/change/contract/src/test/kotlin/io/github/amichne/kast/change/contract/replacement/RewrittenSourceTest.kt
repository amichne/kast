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
    fun `each kept character has its place in both texts, and a written one has none`() {
        val rewrite = rewrite(source.legacyCall("legacyFetch(a, null)", "a"), NameSpelling.QUALIFIED)
        val rewritten = RewrittenSource.compose(source, listOf(rewrite))
        assertEquals("val value = legacyFetch(api.fetch(api.FetchKey(a)), null) // end", rewritten.text)
        for (text in listOf("val value", "a)", "null) //", "end")) {
            val original = if (text == "a)") source.indexOf("(a,") + 1 else source.lastIndexOf(text)
            val new = if (text == "a)") rewritten.text.indexOf("(a)") + 1 else rewritten.text.lastIndexOf(text)
            assertEquals(CounterpartOffset.At(new), rewritten.rewrittenOffset(original), text)
            assertEquals(CounterpartOffset.At(original), rewritten.originalOffset(new), text)
        }
        assertEquals(CounterpartOffset.Absent, rewritten.originalOffset(rewritten.text.indexOf("api.fetch")))
        assertEquals(CounterpartOffset.Absent, rewritten.rewrittenOffset(source.indexOf("legacyFetch(a")))
    }

    private fun rewrite(call: ObservedCall, spelling: NameSpelling) =
        CallRewrite(
            call.expression,
            fetchReplacement.eligible(call).pieces(ReplacementSpelling(spelling, spelling)),
        )
}

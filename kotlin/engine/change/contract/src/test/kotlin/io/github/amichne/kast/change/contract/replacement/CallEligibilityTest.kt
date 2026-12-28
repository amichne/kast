package io.github.amichne.kast.change.contract.replacement

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CallEligibilityTest {
    @Test
    fun `two calls on one line have two results`() {
        val source = "val both = legacyFetch(a, null) + legacyFetch(b, other)"
        val first = source.legacyCall("legacyFetch(a, null)", "a")
        val second = source.legacyCall("legacyFetch(b, other)", "b", "other")
        val eligible = fetchReplacement.eligible(first)
        val rewritten =
            RewrittenSource.compose(source, listOf(CallRewrite(first.expression, eligible.pieces(eligible.first))))
        assertEquals("val both = fetch(FetchKey(a)) + legacyFetch(b, other)", rewritten.text)
        assertEquals(
            CallEligibility.Stays(ResidueDetail.ARGUMENT_NOT_NULL_LITERAL),
            fetchReplacement.eligibility(second),
        )
    }

    @Test
    fun `a call that omits a guarded argument stays, because the recipe does not read a default value`() {
        val source = "legacyFetch(a, null)"
        val call = source.legacyCall(source, "a")
        assertEquals(
            CallEligibility.Stays(ResidueDetail.ARGUMENT_OMITTED),
            fetchReplacement.eligibility(call.copy(arguments = call.arguments.take(1))),
        )
    }

    @Test
    fun `a call with type arguments stays`() {
        val source = "legacyFetch(a, null)"
        assertEquals(
            CallEligibility.Stays(ResidueDetail.TYPE_ARGUMENTS),
            fetchReplacement.eligibility(
                source.legacyCall(source, "a").copy(typeArguments = ObservedTypeArguments.WRITTEN)
            ),
        )
    }

    @Test
    fun `a comment stays only inside an argument that stays`() {
        val outside = "legacyFetch(a, /* none */ null)"
        assertEquals(
            CallEligibility.Stays(ResidueDetail.COMMENT_LOST),
            fetchReplacement.eligibility(
                outside.legacyCall(outside, "a").copy(comments = listOf(outside.rangeOf("/* none */")))
            ),
        )
        val inside = "legacyFetch(a(/* one */ 1), null)"
        val call = inside.legacyCall(inside, "a(/* one */ 1)").copy(comments = listOf(inside.rangeOf("/* one */")))
        val eligible = fetchReplacement.eligible(call)
        assertEquals(
            "fetch(FetchKey(a(/* one */ 1)))",
            RewrittenSource.compose(inside, listOf(CallRewrite(call.expression, eligible.pieces(eligible.first)))).text,
        )
    }

    @Test
    fun `a named argument that changes no order is eligible, and another order stays`() {
        val send = key("v1:function:legacy.send:(kotlin.String,kotlin.Int)")
        val post = key("v1:function:api.post:(kotlin.String,kotlin.Int)")
        val recipe =
            CallReplacementRecipe.admit(
                    old = send,
                    new = post,
                    guards = emptyList(),
                    arguments =
                        listOf("text", "size").map {
                            TemplateArgument(parameter(it), TemplateValue.Argument(parameter(it)))
                        },
                )
                .refined()
        val bound =
            BoundCallReplacement.bind(
                    recipe,
                    RecipeSignatures(
                        old = signature(send, "text", "size"),
                        new = signature(post, "text", "size"),
                        constructors = emptyList(),
                    ),
                )
                .refined()
        val source = "send(size = two(), text = one())"
        val call =
            ObservedCall(
                expression = source.rangeOf(source),
                spelling = NameSpelling.SHORT,
                typeArguments = ObservedTypeArguments.ABSENT,
                arguments =
                    listOf(
                        ObservedArgument(parameter("size"), source.rangeOf("two()"), ArgumentForm.OTHER),
                        ObservedArgument(parameter("text"), source.rangeOf("one()"), ArgumentForm.OTHER),
                    ),
                comments = emptyList(),
            )
        assertEquals(CallEligibility.Stays(ResidueDetail.EVALUATION_ORDER), bound.eligibility(call))
        val named = "legacyFetch(fallback = null, id = a)"
        assertEquals(
            CallEligibility.Eligible::class,
            fetchReplacement.eligibility(
                named.legacyCall(named, "a").let { it.copy(arguments = it.arguments.reversed()) }
            )::class,
        )
    }
}

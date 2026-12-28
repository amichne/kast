package io.github.amichne.kast.change.contract.replacement

import io.github.amichne.kast.change.contract.replacement.CallReplacementRecipeFailure.OfDeclaration
import io.github.amichne.kast.change.contract.replacement.CallReplacementRecipeFailure.OfParameter
import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class CallReplacementRecipeTest {
    @Test
    fun `a recipe names two functions and constructors only`() {
        assertEquals(
            Refinement.Rejected(OfDeclaration(CallReplacementRecipeProblem.NOT_A_FUNCTION, fetchKey)),
            CallReplacementRecipe.admit(
                old = legacyFetch,
                new = fetchKey,
                guards = fallbackIsNull,
                arguments = fetchArguments,
            ),
        )
        assertEquals(
            Refinement.Rejected(OfDeclaration(CallReplacementRecipeProblem.SAME_FUNCTION, legacyFetch)),
            CallReplacementRecipe.admit(
                old = legacyFetch,
                new = legacyFetch,
                guards = fallbackIsNull,
                arguments = fetchArguments,
            ),
        )
        val constructsAFunction =
            listOf(TemplateArgument(parameter("key"), TemplateValue.Construct(fetch, emptyList())))
        assertEquals(
            Refinement.Rejected(OfDeclaration(CallReplacementRecipeProblem.NOT_A_CONSTRUCTOR, fetch)),
            CallReplacementRecipe.admit(
                old = legacyFetch,
                new = fetch,
                guards = fallbackIsNull,
                arguments = constructsAFunction,
            ),
        )
    }

    @Test
    fun `an argument of the old call has one use`() {
        val twice = listOf("first", "second").map { TemplateArgument(parameter(it), TemplateValue.Argument(id)) }
        assertEquals(
            Refinement.Rejected(OfParameter(CallReplacementRecipeProblem.ARGUMENT_USED_TWICE, legacyFetch, id)),
            CallReplacementRecipe.admit(old = legacyFetch, new = fetch, guards = fallbackIsNull, arguments = twice),
        )
        val guardedAndUsed = listOf(ArgumentGuard.IsNullLiteral(id))
        assertEquals(
            Refinement.Rejected(OfParameter(CallReplacementRecipeProblem.ARGUMENT_USED_TWICE, legacyFetch, id)),
            CallReplacementRecipe.admit(
                old = legacyFetch,
                new = fetch,
                guards = guardedAndUsed,
                arguments = fetchArguments,
            ),
        )
    }

    @Test
    fun `a parameter gets one value`() {
        val repeated = fetchArguments + TemplateArgument(parameter("key"), TemplateValue.Argument(parameter("other")))
        assertEquals(
            Refinement.Rejected(OfParameter(CallReplacementRecipeProblem.PARAMETER_REPEATED, fetch, parameter("key"))),
            CallReplacementRecipe.admit(old = legacyFetch, new = fetch, guards = fallbackIsNull, arguments = repeated),
        )
    }

    @Test
    fun `an argument of the old call cannot disappear without a condition`() {
        val unguarded =
            CallReplacementRecipe.admit(
                    old = legacyFetch,
                    new = fetch,
                    guards = emptyList(),
                    arguments = fetchArguments,
                )
                .refined()
        assertEquals(
            Refinement.Rejected(
                OfParameter(CallReplacementRecipeProblem.ARGUMENT_DROPPED, legacyFetch, parameter("fallback"))
            ),
            BoundCallReplacement.bind(unguarded, fetchSignatures),
        )
    }

    @Test
    fun `each name of the recipe exists and each required parameter gets a value`() {
        val recipe =
            CallReplacementRecipe.admit(
                    old = legacyFetch,
                    new = fetch,
                    guards = fallbackIsNull,
                    arguments = fetchArguments,
                )
                .refined()
        assertEquals(
            Refinement.Rejected(OfParameter(CallReplacementRecipeProblem.UNKNOWN_PARAMETER, legacyFetch, id)),
            BoundCallReplacement.bind(
                recipe,
                fetchSignatures.copy(old = signature(legacyFetch, "identifier", "fallback")),
            ),
        )
        assertEquals(
            Refinement.Rejected(
                OfParameter(CallReplacementRecipeProblem.PARAMETER_MISSING, fetch, parameter("timeout"))
            ),
            BoundCallReplacement.bind(recipe, fetchSignatures.copy(new = signature(fetch, "key", "timeout"))),
        )
        assertEquals(
            Refinement.Rejected(
                OfParameter(CallReplacementRecipeProblem.PARAMETER_MISSING, fetchKey, parameter("version"))
            ),
            BoundCallReplacement.bind(
                recipe,
                fetchSignatures.copy(constructors = listOf(signature(fetchKey, "value", "version"))),
            ),
        )
    }

    @Test
    fun `arguments out of the declared order get their names`() {
        val old = key("v1:function:legacy.send:(kotlin.String,kotlin.Int)")
        val new = key("v1:function:api.send:(kotlin.Int,kotlin.String)")
        val recipe =
            CallReplacementRecipe.admit(
                    old = old,
                    new = new,
                    guards = emptyList(),
                    arguments =
                        listOf(
                            TemplateArgument(parameter("body"), TemplateValue.Argument(parameter("text"))),
                            TemplateArgument(parameter("in"), TemplateValue.Argument(parameter("size"))),
                        ),
                )
                .refined()
        val bound =
            BoundCallReplacement.bind(
                    recipe,
                    RecipeSignatures(
                        old = signature(old, "text", "size"),
                        new = signature(new, "in", "body"),
                        constructors = emptyList(),
                    ),
                )
                .refined()
        val source = "send(one, two)"
        val call =
            ObservedCall(
                expression = source.rangeOf(source),
                spelling = NameSpelling.SHORT,
                typeArguments = ObservedTypeArguments.ABSENT,
                arguments =
                    listOf(
                        ObservedArgument(parameter("text"), source.rangeOf("one"), ArgumentForm.OTHER),
                        ObservedArgument(parameter("size"), source.rangeOf("two"), ArgumentForm.OTHER),
                    ),
                comments = emptyList(),
            )
        val eligible = bound.eligible(call)
        val rewrite = CallRewrite(call.expression, eligible.pieces(eligible.first))
        assertEquals("send(body = one, `in` = two)", RewrittenSource.compose(source, listOf(rewrite)).text)
    }

    private val id = parameter("id")
}

package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Which type text names which compiler type, and what a type that the compiler does not resolve proves. */
class DeclarationTypePatternTest {
    @Test
    fun `type text has one canonical form`() {
        val cases =
            mapOf(
                "kotlin.String" to "kotlin.String",
                "kotlin/String" to "kotlin.String",
                " kotlin.collections.Map.Entry< kotlin.String ,*> ?" to
                    "kotlin.collections.Map.Entry<kotlin.String, *>?",
                "shared.Box<out kotlin.Number>" to "shared.Box<out kotlin.Number>",
                "shared.Box<in kotlin.Number?>!" to "shared.Box<in kotlin.Number?>!",
                "() -> kotlin.Unit" to "kotlin.Function0<kotlin.Unit>",
                "(()->kotlin/Unit)?" to "kotlin.Function0<kotlin.Unit>?",
                "(A, B?) -> (C) -> D" to "kotlin.Function2<A, B?, kotlin.Function1<C, D>>",
                "a.Scope.(B) -> C" to "kotlin.Function2<a.Scope, B, C>",
                "a.Scope?.() -> C" to "kotlin.Function1<a.Scope?, C>",
                "suspend a.Scope.() -> C" to "kotlin.coroutines.SuspendFunction1<a.Scope, C>",
                "(suspend () -> C)?" to "kotlin.coroutines.SuspendFunction0<C>?",
                "T & Any" to "T & Any",
            )
        for ((text, canonical) in cases) {
            assertEquals(canonical, DeclarationTypePattern.parse(text).refined().render(), text)
        }
    }

    @Test
    fun `text that names no type is invalid`() {
        val invalid =
            listOf(
                "a.b.",
                "List<",
                "List<>",
                "List<A",
                "A B",
                "(A, B)",
                "()",
                "A??",
                "A!?",
                "suspend A",
                "A,B",
                "->A",
                "1a",
            )
        for (text in invalid) {
            assertEquals(
                Refinement.Rejected(DeclarationTypePatternFailure.INVALID_SYNTAX),
                DeclarationTypePattern.parse(text),
                text,
            )
        }
        assertEquals(
            Refinement.Rejected(DeclarationTypePatternFailure.BLANK),
            DeclarationTypePattern.parse(" "),
        )
        assertEquals(
            Refinement.Rejected(DeclarationTypePatternFailure.TOO_LONG),
            DeclarationTypePattern.parse("a".repeat(DeclarationTypePattern.MAX_LENGTH + 1)),
        )
        assertEquals(
            Refinement.Rejected(DeclarationTypePatternFailure.TOO_DEEP),
            DeclarationTypePattern.parse("(".repeat(DeclarationTypePattern.MAX_NESTING + 1)),
        )
        val arrows = "() -> ".repeat(DeclarationTypePattern.MAX_LENGTH / 6 - 1) + "A"
        assertEquals(true, DeclarationTypePattern.parse(arrows) is Refinement.Refined)
    }

    @Test
    fun `a parameter list separates commas of the list from commas of a type`() {
        val list = "(kotlin.collections.Map<A, B>, (A, B) -> C, vararg kotlin.Int)"
        assertEquals(
            listOf("kotlin.collections.Map<A, B>", "kotlin.Function2<A, B, C>", "vararg kotlin.Int"),
            DeclarationParameterPattern.parseList(list).refined().map { it.render() },
        )
        assertEquals(emptyList<Any>(), DeclarationParameterPattern.parseList("()").refined())
        for (text in listOf("kotlin.Int", "(kotlin.Int", "(kotlin.Int,)", "() -> kotlin.Int")) {
            assertEquals(
                Refinement.Rejected(DeclarationTypePatternFailure.INVALID_SYNTAX),
                DeclarationParameterPattern.parseList(text),
                text,
            )
        }
    }

    @Test
    fun `an exact type differs by name, argument, variance and null state`() {
        val strings = list(type("kotlin.String"))
        assertMatch(DeclarationMatch.MATCHES, "kotlin.collections.List<kotlin.String>", strings)
        for (other in
            listOf(
                "kotlin.collections.List<kotlin.String>?",
                "kotlin.collections.List<kotlin.String?>",
                "kotlin.collections.List<out kotlin.String>",
                "kotlin.collections.List<*>",
                "kotlin.collections.List",
                "kotlin.collections.Set<kotlin.String>",
            )) {
            assertMatch(DeclarationMatch.DIFFERS, other, strings)
        }
    }

    @Test
    fun `a Java type matches each null mark and each bound of its range`() {
        val platform = type("kotlin.String", DeclarationNullability.PLATFORM)
        for (text in listOf("kotlin.String", "kotlin.String?", "kotlin.String!")) {
            assertMatch(DeclarationMatch.MATCHES, text, platform)
        }
        assertMatch(DeclarationMatch.DIFFERS, "kotlin.String!", type("kotlin.String"))

        val range =
            DeclarationType.Between(
                list(platform, "kotlin.collections.MutableList"),
                list(platform).copy(nullability = DeclarationNullability.NULLABLE),
            )
        for (text in
            listOf(
                "kotlin.collections.List<kotlin.String>",
                "kotlin.collections.MutableList<kotlin.String>?",
                "kotlin.collections.List<kotlin.String!>!",
            )) {
            assertMatch(DeclarationMatch.MATCHES, text, range)
        }
        assertMatch(DeclarationMatch.DIFFERS, "kotlin.collections.List<kotlin.Int>", range)
    }

    @Test
    fun `an unresolved part proves no match, and a known difference stays a difference`() {
        val unknown = list(DeclarationType.Unresolved)
        assertMatch(DeclarationMatch.UNPROVEN, "kotlin.collections.List<kotlin.String>", unknown)
        assertMatch(DeclarationMatch.DIFFERS, "kotlin.collections.Set<kotlin.String>", unknown)
    }

    @Test
    fun `a type parameter matches its own name only`() {
        val parameter = DeclarationType.OfTypeParameter("T", DeclarationNullability.NOT_NULL)
        assertMatch(DeclarationMatch.MATCHES, "T", parameter)
        assertMatch(DeclarationMatch.DIFFERS, "R", parameter)
        assertMatch(DeclarationMatch.DIFFERS, "T?", parameter)
    }

    @Test
    fun `class names of a pattern exclude type parameters and function classes`() {
        assertEquals(
            setOf("kotlin.String", "a.Scope"),
            DeclarationTypePattern.parse("(a.Scope, T) -> kotlin.String")
                .refined()
                .classNames()
                .map { it.value }
                .toSet(),
        )
    }

    private fun assertMatch(expected: DeclarationMatch, text: String, type: DeclarationType) =
        assertEquals(expected, DeclarationTypePattern.parse(text).refined().matches(type), "$text <> ${type.render()}")

    private fun type(name: String, nullability: DeclarationNullability = DeclarationNullability.NOT_NULL) =
        DeclarationType.OfClass(DeclarationClassName.parse(name).refined(), emptyList(), nullability)

    private fun list(element: DeclarationType, name: String = "kotlin.collections.List") =
        type(name).copy(arguments = listOf(DeclarationTypeArgument.Projected(DeclarationVariance.INVARIANT, element)))

    private fun <V, F> Refinement<V, F>.refined(): V =
        when (this) {
            is Refinement.Refined -> value
            is Refinement.Rejected -> error("Fixture rejected: $failure")
        }
}

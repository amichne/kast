package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import java.time.Duration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTimeoutPreemptively
import org.junit.jupiter.api.Test

/** Which overloads one parameter list selects. */
class DeclarationParameterListPatternTest {
    @Test
    fun `a parameter list separates commas of the list from commas of a type`() {
        val list = pattern("(kotlin.collections.Map<A, B>, (A, B) -> C, vararg kotlin.Int)")
        assertEquals(
            listOf("kotlin.collections.Map<A, B>", "kotlin.Function2<A, B, C>", "vararg kotlin.Int"),
            list.parameters.map { it.arity.prefix() + it.type.render() },
        )
        assertEquals(emptyList<Any>(), pattern("()").parameters)
    }

    @Test
    fun `text that is no list is invalid`() {
        val invalid =
            listOf(
                "kotlin.Int",
                "(kotlin.Int",
                "(kotlin.Int,)",
                "() -> kotlin.Int",
                "<>",
                "<,>(kotlin.Int)",
                "<T(T)",
                "<T>",
                "<T, T>(T)",
                "<T, T : a.B>(T)",
                "<a.T>(T)",
                "<T :>(T)",
                "<T : a.B : a.C>(T)",
                "<T>(T<a.B>)",
                "(T : a.B)",
            )
        for (text in invalid) {
            assertEquals(
                Refinement.Rejected(DeclarationTypePatternFailure.INVALID_SYNTAX),
                DeclarationParameterListPattern.parse(text),
                text,
            )
        }
    }

    @Test
    fun `overloads that differ only in a bound need the bound in the text`() {
        val number = type("kotlin.Number")
        val any = type("kotlin.Any", DeclarationNullability.NULLABLE)
        val unbounded = function(listOf(typeParameter("T", any)), single(T))
        val bounded = function(listOf(typeParameter("T", number)), single(T))
        val twice = function(listOf(typeParameter("T", number, comparable(T))), single(T))
        val overloads = listOf(unbounded, bounded, twice)

        assertEquals(
            listOf("<T>(T)", "<T : kotlin.Number>(T)", "<T : kotlin.Number, T : kotlin.Comparable<T>>(T)"),
            overloads.map { it.renderParameters() },
        )
        for (overload in overloads) assertSelects(overload.renderParameters(), overload, overloads)
        assertSelects("<T : kotlin.Any?>(T)", unbounded, overloads)
        assertSelects("<T : kotlin.Comparable<T>, T : kotlin.Number>(T)", twice, overloads)
    }

    @Test
    fun `a name is a type parameter only where the list declares it`() {
        val parameter = function(listOf(typeParameter("T")), single(T))
        val rootClass = function(emptyList(), single(type("T")))
        assertSelects("<T>(T)", parameter, listOf(parameter, rootClass))
        assertSelects("(T)", rootClass, listOf(parameter, rootClass))
        assertEquals(
            setOf("a.Box", "Strin"),
            pattern("<A : a.Box<B>, B>(A, Strin)").classNames().map { it.value }.toSet(),
        )
    }

    @Test
    fun `text without type parameters compares none`() {
        val generic = function(listOf(typeParameter("T")), single(type("kotlin.String")))
        assertEquals("<T>(kotlin.String)", generic.renderParameters())
        assertEquals(DeclarationMatch.MATCHES, pattern("(kotlin.String)").matches(generic))
        assertEquals(DeclarationMatch.DIFFERS, pattern("<T : kotlin.Number>(kotlin.String)").matches(generic))
    }

    @Test
    fun `an empty declaration selects the function without type parameters`() {
        val text = single(type("kotlin.String"))
        val generic = function(listOf(typeParameter("T")), text)
        val plain = function(emptyList(), text)
        assertSelects("<>(kotlin.String)", plain, listOf(generic, plain))
        assertSelects("<T>(kotlin.String)", generic, listOf(generic, plain))
    }

    @Test
    fun `neither the name nor the order of a type parameter decides`() {
        val first = DeclarationType.OfTypeParameter("A", DeclarationNullability.NOT_NULL)
        val second = DeclarationType.OfTypeParameter("B", DeclarationNullability.NOT_NULL)
        val declared = listOf(typeParameter("A", comparable(second)), typeParameter("B"))
        val inOrder = function(declared, single(first), single(second))
        val swapped = function(declared, single(second), single(first))
        val overloads = listOf(inOrder, swapped)
        assertSelects("<X : kotlin.Comparable<Y>, Y>(X, Y)", inOrder, overloads)
        assertSelects("<B : kotlin.Comparable<A>, A>(B, A)", inOrder, overloads)
        assertSelects("<A : kotlin.Comparable<B>, B>(B, A)", swapped, overloads)
        assertSelects("<Y, X : kotlin.Comparable<Y>>(X, Y)", inOrder, overloads)
        assertEquals(DeclarationMatch.DIFFERS, pattern("<X : kotlin.Comparable<X>, Y>(X, Y)").matches(inOrder))
    }

    @Test
    fun `a type parameter that the parameters do not use is paired by its bounds`() {
        val declared =
            listOf(typeParameter("A"), typeParameter("B", type("a.First")), typeParameter("C", type("a.Second")))
        val unused = function(declared)
        assertEquals(DeclarationMatch.MATCHES, pattern("<X : a.Second, Y, Z : a.First>()").matches(unused))
        assertEquals(DeclarationMatch.DIFFERS, pattern("<X : a.Second, Y, Z : a.Second>()").matches(unused))
        val broken = function(declared.drop(1) + typeParameter("D", DeclarationType.Unresolved))
        assertEquals(DeclarationMatch.UNPROVEN, pattern("<X : a.Second, Y : a.Third, Z : a.First>()").matches(broken))
        assertEquals(DeclarationMatch.DIFFERS, pattern("<X : a.Third, Y : a.Third, Z : a.First>()").matches(broken))
    }

    @Test
    fun `many type parameters that the parameters do not use need no search of every order`() {
        val names = (0 until 16).map { "P$it" }
        val open = names.joinToString(", ")
        val linked = names.joinToString(", ") { "$it : kotlin.Comparable<$it>" }
        val unbounded = function(names.map { typeParameter(it) })
        val recursive =
            function(names.map { typeParameter(it, comparable(DeclarationType.OfTypeParameter(it, T.nullability))) })
        val unresolved = function(names.map { typeParameter(it, DeclarationType.Unresolved) })
        val numbers = function(names.mapIndexed { at, name -> typeParameter(name, type(if (at < 7) "a.A" else "a.B")) })
        val moreOfA = names.withIndex().joinToString(", ") { (at, name) -> "$name : ${if (at < 8) "a.A" else "a.B"}" }
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            assertEquals(DeclarationMatch.MATCHES, pattern("<$open>()").matches(unbounded))
            assertEquals(DeclarationMatch.DIFFERS, pattern("<$open : kotlin.Number>()").matches(unbounded))
            assertEquals(DeclarationMatch.MATCHES, pattern("<$linked>()").matches(recursive))
            assertEquals(DeclarationMatch.DIFFERS, pattern("<$linked, P15 : a.A>()").matches(recursive))
            assertEquals(DeclarationMatch.UNPROVEN, pattern("<$linked>()").matches(unresolved))
            assertEquals(DeclarationMatch.DIFFERS, pattern("<$linked, P15 : a.A>()").matches(unresolved))
            assertEquals(DeclarationMatch.DIFFERS, pattern("<$moreOfA>()").matches(numbers))
        }
    }

    @Test
    fun `type parameters that only the bound of another one tells apart are not interchangeable`() {
        val first = DeclarationType.OfTypeParameter("A", DeclarationNullability.NOT_NULL)
        val one = function(listOf(typeParameter("A"), typeParameter("B"), typeParameter("C", comparable(first))))
        val both = function(one.typeParameters + typeParameter("D", comparable(first)))
        for (named in listOf("P", "Q")) {
            val text = "<P, Q, R : kotlin.Comparable<$named>, S : kotlin.Comparable<P>>()"
            val expected = if (named == "P") DeclarationMatch.MATCHES else DeclarationMatch.DIFFERS
            assertEquals(DeclarationMatch.MATCHES, pattern("<P, Q, R : kotlin.Comparable<$named>>()").matches(one))
            assertEquals(expected, pattern(text).matches(both), text)
        }
    }

    @Test
    fun `a comparison that needs too many attempts ends without an answer`() {
        val names = (0 until 12).map { "P$it" }
        fun bounds(named: (String) -> String) = names.map { "B$it : kotlin.Comparable<${named(it)}>" }
        val linked =
            function(
                names.flatMap { name ->
                    val bound = DeclarationType.OfTypeParameter(name, DeclarationNullability.NOT_NULL)
                    listOf(typeParameter(name), typeParameter("B$name", comparable(bound)))
                }
            )
        val same = (names + bounds { it }).joinToString(", ")
        val shared = (names + bounds { if (it == "P11") "P10" else it }).joinToString(", ")
        assertTimeoutPreemptively(Duration.ofSeconds(5)) {
            assertEquals(DeclarationMatch.MATCHES, pattern("<$same>()").matches(linked))
            assertEquals(DeclarationMatch.UNDECIDED, pattern("<$shared>()").matches(linked))
        }
    }

    @Test
    fun `a repeated bound does not stand for a bound that the text leaves out`() {
        val twice = function(listOf(typeParameter("T", type("a.First"), type("a.Second"))), single(T))
        assertEquals(DeclarationMatch.MATCHES, pattern("<T : a.Second, T : a.First>(T)").matches(twice))
        assertEquals(DeclarationMatch.DIFFERS, pattern("<T : a.First, T : a.First>(T)").matches(twice))
    }

    @Test
    fun `a Java primitive and its object are two overloads`() {
        for (arity in DeclarationParameterArity.entries) {
            val primitive = function(emptyList(), DeclarationParameter(type("kotlin.Int"), arity))
            val wrapped = function(emptyList(), DeclarationParameter(type("kotlin.Int").asJavaObject(), arity))
            for (overload in listOf(primitive, wrapped)) {
                assertSelects(overload.renderParameters(), overload, listOf(primitive, wrapped))
            }
        }
        val text = function(emptyList(), single(type("kotlin.String", DeclarationNullability.PLATFORM)))
        assertEquals(DeclarationMatch.MATCHES, pattern("(kotlin.String)").matches(text))
    }

    @Test
    fun `an unresolved bound proves no match`() {
        val broken = function(listOf(typeParameter("T", DeclarationType.Unresolved)), single(T))
        assertEquals(DeclarationMatch.UNPROVEN, pattern("<T : kotlin.Number>(T)").matches(broken))
        assertEquals(DeclarationMatch.DIFFERS, pattern("<T>(T)").matches(broken))
        assertEquals(DeclarationMatch.DIFFERS, pattern("<T : kotlin.Number>(T, T)").matches(broken))
    }

    private fun assertSelects(
        text: String,
        expected: DeclarationTypes.Function,
        overloads: List<DeclarationTypes.Function>,
    ) = assertEquals(listOf(expected), overloads.filter { pattern(text).matches(it) == DeclarationMatch.MATCHES }, text)

    private fun pattern(text: String): DeclarationParameterListPattern =
        when (val parsed = DeclarationParameterListPattern.parse(text)) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> error("$text: ${parsed.failure}")
        }

    private fun function(typeParameters: List<DeclarationTypeParameter>, vararg parameters: DeclarationParameter) =
        DeclarationTypes.Function(
            context = emptyList(),
            typeParameters = typeParameters,
            receiver = DeclarationReceiver.Absent,
            parameters = parameters.toList(),
            result = type("kotlin.Unit"),
        )

    private fun typeParameter(name: String, vararg bounds: DeclarationType) =
        DeclarationTypeParameter.of(name, bounds.toList())

    private fun single(type: DeclarationType) = DeclarationParameter(type, DeclarationParameterArity.SINGLE)

    private fun comparable(element: DeclarationType) =
        type("kotlin.Comparable")
            .copy(arguments = listOf(DeclarationTypeArgument.Projected(DeclarationVariance.INVARIANT, element)))

    private fun type(name: String, nullability: DeclarationNullability = DeclarationNullability.NOT_NULL) =
        when (val parsed = DeclarationClassName.parse(name)) {
            is Refinement.Refined -> DeclarationType.OfClass(parsed.value, emptyList(), nullability)
            is Refinement.Rejected -> error("$name: ${parsed.failure}")
        }

    private companion object {
        val T = DeclarationType.OfTypeParameter("T", DeclarationNullability.NOT_NULL)
    }
}

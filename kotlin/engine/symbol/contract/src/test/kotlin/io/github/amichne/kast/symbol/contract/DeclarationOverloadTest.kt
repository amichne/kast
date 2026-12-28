package io.github.amichne.kast.symbol.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class DeclarationOverloadTest {
    @Test
    fun `each compiler fact that separates two overloads is in the text`() {
        val int = type("kotlin/Int")
        val number = DeclarationTypeParameter.of("T", listOf(type("kotlin/Number")))
        val any = DeclarationTypeParameter.of("T", listOf(type("kotlin/Any", NULLABLE)))

        assertEquals("(kotlin.Int)", function(single(int)))
        assertEquals("(vararg kotlin.Int)", function(DeclarationParameter(int, DeclarationParameterArity.VARARG)))
        assertEquals("<T:kotlin.Number>(T)", function(single(T), typeParameters = listOf(number)))
        assertEquals("<T>(T)", function(single(T), typeParameters = listOf(any)))
        assertEquals("context[demo.A,demo.B]()", function(contexts = listOf(type("demo/A"), type("demo/B"))))
        assertEquals("[kotlin.Int]()", function(receiver = DeclarationReceiver.Present(int)))
        assertEquals("():kotlin.Int", function(callers = DeclarationVisibilityToCallers.Hidden(int)))
    }

    @Test
    fun `a type parameter states each bound`() {
        val bounds = listOf(type("kotlin/CharSequence"), list(type("demo/A")))
        assertEquals(
            "<A,B:kotlin.CharSequence&kotlin.collections.List<demo.A>>()",
            function(
                typeParameters =
                    listOf(DeclarationTypeParameter.of("A", emptyList()), DeclarationTypeParameter.of("B", bounds))
            ),
        )
    }

    @Test
    fun `each form of a type has its own text`() {
        val some = type("demo/Some")
        val texts =
            mapOf(
                "demo.Some" to some,
                "demo.Some?" to type("demo/Some", NULLABLE),
                "demo.Some!" to type("demo/Some", DeclarationNullability.PLATFORM),
                "demo.Outer.Inner" to type("demo/Outer.Inner"),
                "demo.`Some Test`" to type("demo/Some Test"),
                "T" to T,
                "T?" to T.copy(nullability = NULLABLE),
                "T&Any" to T.copy(nullability = DeclarationNullability.DEFINITELY_NOT_NULL),
                ".T" to type("T"),
                "kotlin.collections.List<demo.Some>" to list(some),
                "kotlin.collections.List<*>" to
                    type("kotlin/collections/List").copy(arguments = listOf(DeclarationTypeArgument.Star)),
                "kotlin.collections.List<in demo.Some>" to list(some, DeclarationVariance.IN),
                "kotlin.collections.List<out demo.Some>?" to
                    list(some, DeclarationVariance.OUT).copy(nullability = NULLABLE),
                "kotlin.collections.List<outT>" to list(T.copy(name = "outT")),
                "(.A...B?)" to DeclarationType.Between(type("A"), type("B", NULLABLE)),
            )

        assertEquals(texts.keys.map { "($it)" }, texts.values.map { function(single(it)) })
    }

    @Test
    fun `a type without a name leaves the overload unstated`() {
        val open = listOf(DeclarationType.Unresolved, DeclarationType.Unnamed, DeclarationType.Dynamic)

        for (type in open + open.map(::list) + open.map { DeclarationType.Between(T, it) }) assertEquals(
            DeclarationOverload.Unstated,
            DeclarationOverload.of(facts(single(type))),
        )
    }

    @Test
    fun `stored text returns to the same overload and other text does not`() {
        val function = DeclarationOverload.of(facts(single(T))).storedText()

        assertEquals(function, restored(CompilerSymbolKind.FUNCTION, function))
        assertEquals("", restored(CompilerSymbolKind.PROPERTY, ""))
        assertEquals(null, restored(CompilerSymbolKind.CLASSLIKE, null))
        assertEquals(REJECTED, DeclarationOverload.restore(CompilerSymbolKind.CLASSLIKE, ""))
        assertEquals(REJECTED, DeclarationOverload.restore(CompilerSymbolKind.PROPERTY, function))
    }

    @Test
    fun `the parameters of a compiled Java method are not those of a Kotlin function`() {
        val java = DeclarationOverload.ofJava(listOf("java.lang.String"))

        assertEquals(
            Refinement.Refined(java),
            DeclarationOverload.restore(CompilerSymbolKind.FUNCTION, java.storedText()),
        )
        assertEquals(REJECTED, DeclarationOverload.restore(CompilerSymbolKind.CONSTRUCTOR, java.storedText()))
        assertEquals(REJECTED, DeclarationOverload.restore(CompilerSymbolKind.FUNCTION, "java(java.lang.String"))
        assertEquals(DeclarationOverload.Unstated, DeclarationOverload.ofJava(listOf("java.util.List<E>")))
    }

    @Test
    fun `malformed text is rejected`() {
        val malformed =
            listOf(
                "",
                "(",
                "()x",
                "(kotlin.Int,)",
                "(kotlin.Int, kotlin.Int)",
                "(kotlin/Int)",
                "(kotlin..Int)",
                "(vararg)(",
                "(a b)",
                "(demo.`Some`)",
                "(demo.`Some Test)",
                "(demo.``)",
                "(demo.A&Any)",
                "(T??)",
                "(T<demo.A>)",
                "(demo.A<>)",
                "((T.T))",
                "<>()",
                "<T:>()",
                "<1>()",
                "context[]()",
                "[]()",
                "():",
                "(" + "a.A<".repeat(100) + "T" + ">".repeat(100) + ")",
            )

        for (text in malformed) assertEquals(
            REJECTED,
            DeclarationOverload.restore(CompilerSymbolKind.FUNCTION, text),
            text,
        )
    }

    private fun restored(kind: CompilerSymbolKind, text: String?): String? =
        (DeclarationOverload.restore(kind, text) as Refinement.Refined).value.storedText()

    /** The text of a function, which its own grammar admits. */
    private fun function(
        vararg parameters: DeclarationParameter,
        typeParameters: List<DeclarationTypeParameter> = emptyList(),
        contexts: List<DeclarationType> = emptyList(),
        receiver: DeclarationReceiver = DeclarationReceiver.Absent,
        callers: DeclarationVisibilityToCallers = DeclarationVisibilityToCallers.Callable,
    ): String? {
        val facts =
            facts(*parameters)
                .copy(typeParameters = typeParameters, contexts = contexts, receiver = receiver, callers = callers)
        return restored(CompilerSymbolKind.FUNCTION, DeclarationOverload.of(facts).storedText())
    }

    private fun facts(vararg parameters: DeclarationParameter) =
        DeclarationOverloadFacts(
            typeParameters = emptyList(),
            contexts = emptyList(),
            receiver = DeclarationReceiver.Absent,
            parameters = DeclarationParameters.Of(parameters.toList()),
            callers = DeclarationVisibilityToCallers.Callable,
        )

    private fun single(type: DeclarationType) = DeclarationParameter(type, DeclarationParameterArity.SINGLE)

    private fun type(name: String, nullability: DeclarationNullability = DeclarationNullability.NOT_NULL) =
        when (val parsed = DeclarationClassName.fromCompiler(name)) {
            is Refinement.Refined -> DeclarationType.OfClass(parsed.value, emptyList(), nullability)
            is Refinement.Rejected -> error("$name: ${parsed.failure}")
        }

    private fun list(type: DeclarationType, variance: DeclarationVariance = DeclarationVariance.INVARIANT) =
        type("kotlin/collections/List").copy(arguments = listOf(DeclarationTypeArgument.Projected(variance, type)))

    private companion object {
        val NULLABLE = DeclarationNullability.NULLABLE
        val T = DeclarationType.OfTypeParameter("T", DeclarationNullability.NOT_NULL)
        val REJECTED = Refinement.Rejected(DeclarationOverloadFailure.MALFORMED)
    }
}

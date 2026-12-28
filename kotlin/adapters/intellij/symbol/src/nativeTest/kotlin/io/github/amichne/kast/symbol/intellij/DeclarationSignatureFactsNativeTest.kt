package io.github.amichne.kast.symbol.intellij

/** The facts that tell one overload from another. */
class DeclarationSignatureFactsNativeTest : DeclarationFactsNativeFixture() {
    fun testSignatureTypesSeparateOverloads() {
        prepare(
            "Types.kt" to
                """
                package sample
                typealias Names = List<String>
                fun fetch(id: String) = 1
                fun fetch(id: String, options: Names?) = 1
                fun fetch(vararg id: String) = 1
                fun <T> T.fetch(block: suspend T.(Int) -> Unit): Set<*> = TODO()
                fun fetch(missing: Missing) = 1
                fun inferred() = object { val a = 1 }
                """
        )
        assertEquals(
            listOf(
                "(kotlin.String): kotlin.Int",
                "(kotlin.String, kotlin.collections.List<kotlin.String>?): kotlin.Int",
                "(vararg kotlin.String): kotlin.Int",
                "T.<T>(kotlin.coroutines.SuspendFunction2<T, kotlin.Int, kotlin.Unit>): kotlin.collections.Set<*>",
                "(<unresolved>): kotlin.Int",
            ),
            allFacts("fetch").map { it.types.text() },
        )
    }

    fun testFactsSeparateOverloadsThatTheValueTypesDoNot() {
        prepare(
            "Pairs.kt" to
                """
                package sample
                class Scope
                fun <T> pick(value: T) = 1
                fun <T : Number> pick(value: T) = 1
                fun <T> pick(value: T) where T : Number, T : Comparable<T> = 1
                context(scope: Scope) fun scoped(x: Int) = 1
                fun scoped(x: Int) = 1
                @JvmName("texts") fun List<String>.only() = 1
                @JvmName("counts") fun List<Int>.only() = 1
                class Box<E : Scope, Unused> { fun <R> put(item: E, into: (R) -> E) = 1 }
                """
        )
        assertEquals(
            listOf("<T>(T)", "<T : kotlin.Number>(T)", "<T : kotlin.Number, T : kotlin.Comparable<T>>(T)"),
            allFacts("pick").map { it.parameterText() },
        )
        assertEquals(
            listOf("context(sample.Scope) (kotlin.Int): kotlin.Int", "(kotlin.Int): kotlin.Int"),
            allFacts("scoped").map { it.types.text() },
        )
        assertEquals(
            listOf(
                "kotlin.collections.List<kotlin.String>.(): kotlin.Int",
                "kotlin.collections.List<kotlin.Int>.(): kotlin.Int",
            ),
            allFacts("only").map { it.types.text() },
        )
        assertEquals("<R, E : sample.Scope>(E, kotlin.Function1<R, E>)", facts("put").parameterText())
    }

    fun testJavaFactsSeparateAPrimitiveFromItsObject() {
        prepare(
            "Pairs.java" to
                """
                package sample;
                import org.jetbrains.annotations.NotNull;
                public class Pairs {
                    public void box(int x) {}
                    public void box(Integer x) {}
                    public void marked(@NotNull Integer x) {}
                    public <T extends Number> void bounded(T x, java.util.List<T> all) {}
                }
                """,
            "NotNull.java" to "package org.jetbrains.annotations;\npublic @interface NotNull {}\n",
        )
        assertEquals(listOf("(kotlin.Int)", "(kotlin.Int!)"), allFacts("box").map { it.parameterText() })
        assertEquals("(kotlin.Int!)", facts("marked").parameterText())
        assertEquals(
            "<T : kotlin.Number!>(T!, kotlin.collections.List<T!>!)",
            facts("bounded").parameterText(),
        )
    }
}

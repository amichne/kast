package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.protocol.contract.DeclarationKeyAbsenceDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryInclusionPolicyDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoverySourcePolicyDocument
import io.github.amichne.kast.protocol.contract.QueryExpansionScopeDocument
import io.github.amichne.kast.protocol.contract.QueryLocalDeclarationsDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.QuerySymbolKeyDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import kotlinx.coroutines.runBlocking

/** Two declarations that legal source holds side by side never share a key, and each key finds its own one. */
internal class NativeDeclarationKeyOverloadTest : NativeDeclarationKeyCase() {
    fun testAVarargParameterIsNotItsElement() = runBlocking {
        val sources =
            mapOf(
                "demo/Log.kt" to
                    """
                    package demo
                    fun log(message: String) = Unit
                    fun log(vararg messages: String) = Unit
                    """
                        .trimIndent(),
                "demo/Calls.java" to
                    """
                    package demo;
                    public class Calls {
                        public void log(String message) {}
                        public void log(String... messages) {}
                    }
                    """
                        .trimIndent(),
            )

        assertKeys(
            sources,
            "log",
            "v1:function:demo.log:(kotlin.String)",
            "v1:function:demo.log:(vararg kotlin.String)",
            "v1:function:demo.Calls.log:(kotlin.String!)",
            "v1:function:demo.Calls.log:(vararg kotlin.String!)",
        )
    }

    fun testABoundOfATypeParameterTellsOverloadsApart() = runBlocking {
        val sources =
            mapOf(
                "demo/Bounds.kt" to
                    """
                    package demo
                    fun <T : Number> show(value: T) = 1
                    fun <T : CharSequence> show(value: T) = 2
                    fun <T> show(value: T) where T : Number, T : Comparable<T> = 3
                    fun <T : Number> T.show() = 4
                    fun <T : CharSequence> T.show() = 5
                    """
                        .trimIndent(),
                "demo/Shows.java" to
                    """
                    package demo;
                    public class Shows {
                        public <T extends Number> void show(T value) {}
                        public <T extends CharSequence> void show(T value) {}
                    }
                    """
                        .trimIndent(),
            )

        assertKeys(
            sources,
            "show",
            "v1:function:demo.show:<T:kotlin.Number>(T)",
            "v1:function:demo.show:<T:kotlin.CharSequence>(T)",
            "v1:function:demo.show:<T:kotlin.Number&kotlin.Comparable<T>>(T)",
            "v1:function:demo.show:<T:kotlin.Number>[T]()",
            "v1:function:demo.show:<T:kotlin.CharSequence>[T]()",
            "v1:function:demo.Shows.show:<T:kotlin.Number!>(T!)",
            "v1:function:demo.Shows.show:<T:kotlin.CharSequence!>(T!)",
        )
    }

    fun testAnExtensionPropertyStatesTheBoundOfItsReceiver() = runBlocking {
        val sources =
            mapOf(
                "demo/Sizes.kt" to
                    """
                    package demo
                    val <T : Number> List<T>.total: Int @JvmName("numbers") get() = 1
                    val <T : CharSequence> List<T>.total: Int @JvmName("texts") get() = 2
                    val List<*>.total: Int @JvmName("others") get() = 3
                    """
                        .trimIndent()
            )

        assertKeys(
            sources,
            "total",
            "v1:property:demo.total:<T:kotlin.Number>[kotlin.collections.List<T>]",
            "v1:property:demo.total:<T:kotlin.CharSequence>[kotlin.collections.List<T>]",
            "v1:property:demo.total:[kotlin.collections.List<*>]",
        )
    }

    fun testContextsAndReceiversTellOverloadsApart() = runBlocking {
        val sources =
            mapOf(
                "demo/Scopes.kt" to
                    """
                    package demo
                    class A
                    class B
                    context(scope: A) fun open(value: Int) = 1
                    context(scope: B) fun open(value: Int) = 2
                    @JvmName("ints") fun List<Int>.open() = 3
                    @JvmName("strings") fun List<String>.open() = 4
                    """
                        .trimIndent()
            )

        assertKeys(
            sources,
            "open",
            "v1:function:demo.open:context[demo.A](kotlin.Int)",
            "v1:function:demo.open:context[demo.B](kotlin.Int)",
            "v1:function:demo.open:[kotlin.collections.List<kotlin.Int>]()",
            "v1:function:demo.open:[kotlin.collections.List<kotlin.String>]()",
        )
    }

    fun testAHiddenDeclarationStatesItsType() = runBlocking {
        val sources =
            mapOf(
                "demo/Api.kt" to
                    """
                    package demo
                    fun size() = 1L
                    @Deprecated("Kept for compiled callers", level = DeprecationLevel.HIDDEN)
                    fun size(): Int = 1
                    class Api {
                        val size: Long = 1L
                        @Deprecated("Kept for compiled callers", level = DeprecationLevel.HIDDEN)
                        @get:JvmName("oldSize")
                        val size: Int get() = 1
                    }
                    """
                        .trimIndent()
            )

        assertKeys(
            sources,
            "size",
            "v1:function:demo.size:()",
            "v1:function:demo.size:():kotlin.Int",
            "v1:property:demo.Api.size",
            "v1:property:demo.Api.size::kotlin.Int",
        )
    }

    fun testAJavaWrapperIsNotItsPrimitive() = runBlocking {
        val sources =
            mapOf(
                "org/jetbrains/annotations/NotNull.java" to
                    "package org.jetbrains.annotations;\npublic @interface NotNull {}\n",
                "demo/Boxes.java" to
                    """
                    package demo;
                    import org.jetbrains.annotations.NotNull;
                    public class Boxes {
                        public void put(int value) {}
                        public void put(@NotNull Integer value) {}
                        public void put(Long value) {}
                        public void put(long value) {}
                    }
                    """
                        .trimIndent(),
            )

        assertKeys(
            sources,
            "put",
            "v1:function:demo.Boxes.put:(kotlin.Int)",
            "v1:function:demo.Boxes.put:(kotlin.Int!)",
            "v1:function:demo.Boxes.put:(kotlin.Long)",
            "v1:function:demo.Boxes.put:(kotlin.Long!)",
        )
    }

    /** Kast writes each type itself, so an update of the compiler must not change one of these keys. */
    fun testEachFormOfATypeHasAFixedText() = runBlocking {
        val sources =
            mapOf(
                "demo/Forms.kt" to
                    """
                    package demo
                    class `Some Test`
                    class SomeTest
                    fun form(value: `Some Test`) = 1
                    fun form(value: SomeTest) = 2
                    fun form(value: MutableList<out Number>, other: MutableList<in Int>) = 3
                    fun <T> form(value: T & Any, other: T?) = 4
                    fun form(value: suspend String.(Int) -> Unit) = 5
                    fun form(value: Map.Entry<String, *>) = 6
                    """
                        .trimIndent(),
                "demo/Forms.java" to
                    """
                    package demo;
                    import java.util.List;
                    public class Forms {
                        public void form(List<String> values, String[] names, int[] counts) {}
                        public <T> void form(T value) {}
                    }
                    """
                        .trimIndent(),
            )

        assertKeys(
            sources,
            "form",
            "v1:function:demo.form:(demo.`Some Test`)",
            "v1:function:demo.form:(demo.SomeTest)",
            "v1:function:demo.form:(kotlin.collections.MutableList<out kotlin.Number>," +
                "kotlin.collections.MutableList<in kotlin.Int>)",
            "v1:function:demo.form:<T>(T&Any,T?)",
            "v1:function:demo.form:(kotlin.coroutines.SuspendFunction2<kotlin.String,kotlin.Int,kotlin.Unit>)",
            "v1:function:demo.form:(kotlin.collections.Map.Entry<kotlin.String,*>)",
            "v1:function:demo.Forms.form:" +
                "((kotlin.collections.MutableList<kotlin.String!>..kotlin.collections.List<kotlin.String!>?)," +
                "(kotlin.Array<kotlin.String!>..kotlin.Array<out kotlin.String!>?),kotlin.IntArray!)",
            "v1:function:demo.Forms.form:<T>(T!)",
        )
    }

    fun testAJavaEnumConstantHasAKey() = runBlocking {
        val sources = mapOf("demo/Level.java" to "package demo;\npublic enum Level { HIGH, LOW }\n")

        assertKeys(sources, "HIGH", "v1:enum_entry:demo.Level.HIGH")
    }

    fun testATypeThatDoesNotResolveLeavesNoKey() = runBlocking {
        val fixture =
            checkout("only", sdk(), mapOf("demo/Broken.kt" to "package demo\nfun broken(value: Missing) = 1\n"))
        val broken = fixture.rows(run(declared("broken"))).single()

        assertEquals(
            QuerySymbolKeyDocument.Unavailable(DeclarationKeyAbsenceDocument.UNSUPPORTED_SIGNATURE),
            broken.key,
        )
    }

    fun testAGeneratedDeclarationHasNoKey() = runBlocking {
        val fixture =
            generatedCheckout(
                mapOf(
                    "main/demo/A.kt" to
                        """
                        package demo
                        private fun hidden() = 1
                        fun caller() = generated() + hidden()
                        """
                            .trimIndent(),
                    "gen/demo/Gen.kt" to
                        """
                        package demo
                        fun generated() = hidden()
                        private fun hidden() = 2
                        """
                            .trimIndent(),
                )
            )
        val step = QueryStepDocument.Related(RelationKindDocument.CALLEES, INCLUDING_GENERATED)
        val callees = fixture.rows(run(declared("caller"), step)).associate { it.name?.value to it.key }

        assertEquals(
            QuerySymbolKeyDocument.Unavailable(DeclarationKeyAbsenceDocument.NOT_AUTHORED_SOURCE),
            callees["generated"],
        )
        val hidden = "v1:function:demo.hidden:()"
        assertEquals(hidden, text(checkNotNull(callees["hidden"])))
        assertEquals("A.kt", fixture.rows(run(source(hidden))).single().location?.file?.value?.substringAfterLast('/'))
    }

    /** The declarations of [name] have exactly [expected], and each key finds the declaration that printed it. */
    private suspend fun assertKeys(sources: Map<String, String>, name: String, vararg expected: String) {
        val fixture = checkout("only", sdk(), sources)
        val rows = fixture.rows(run(declared(name)))
        assertEquals(expected.sorted(), rows.map { text(checkNotNull(it.key)) }.sorted())
        for (row in rows) {
            val found = fixture.rows(run(source(text(checkNotNull(row.key))))).single()
            assertEquals(row.symbolId, found.symbolId)
        }
    }

    private fun declared(name: String) = named(name, QueryLocalDeclarationsDocument.EXCLUDE)
}

private val INCLUDING_GENERATED =
    QueryExpansionScopeDocument.Sources(
        sourceSets = packetQueryList(listOf(packetQueryText("main"))),
        directory = null,
        sourcePolicy = QueryDiscoverySourcePolicyDocument.PRODUCTION_ONLY,
        generatedSources = QueryDiscoveryInclusionPolicyDocument.INCLUDE,
    )

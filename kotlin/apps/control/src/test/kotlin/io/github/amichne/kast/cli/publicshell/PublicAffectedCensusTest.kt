package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.publicshell.AffectedCensusTrait.DATA_COMPONENT
import io.github.amichne.kast.cli.publicshell.AffectedCensusTrait.JVM_NAME
import io.github.amichne.kast.cli.publicshell.AffectedCensusTrait.OPERATOR
import io.github.amichne.kast.cli.publicshell.AffectedCensusTrait.OVERRIDE
import io.github.amichne.kast.cli.publicshell.AffectedCensusUnread.UnreadSyntax
import io.github.amichne.kast.cli.publicshell.AffectedKind.CLASSLIKE
import io.github.amichne.kast.cli.publicshell.AffectedKind.CONSTRUCTOR
import io.github.amichne.kast.cli.publicshell.AffectedKind.ENUM_ENTRY
import io.github.amichne.kast.cli.publicshell.AffectedKind.FUNCTION
import io.github.amichne.kast.cli.publicshell.AffectedKind.PROPERTY
import io.github.amichne.kast.cli.publicshell.AffectedKind.TYPE_ALIAS
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test

class PublicAffectedCensusTest {
    /** Each declaration as name, kind, whether it is local, and its traits. */
    private fun census(text: String, language: AffectedLanguage = AffectedLanguage.KOTLIN) =
        affectedCensus(text, language).declarations.map { listOf(it.name, it.kind, it.local, it.traits) }

    private fun member(name: String, kind: AffectedKind, vararg traits: AffectedCensusTrait) =
        listOf(name, kind, false, traits.toSet())

    private fun local(name: String, kind: AffectedKind) = listOf(name, kind, true, emptySet<AffectedCensusTrait>())

    private val kotlinFile =
        """
        package demo
        typealias Id = String
        data class Point(val x: Int, var y: Int, z: Int) : Shape() {
            override fun area(): Int {
                val (first, _) = pair()
                val square = { side: Int -> val doubled = side * 2; doubled }
                return first
            }
            operator fun plus(other: Point) = Point(x + other.x, y, 0)
            @get:JvmName("size") val <T> List<T>.count: Int get() = size
            constructor() : this(0, 0, 0)
            companion object { const val ORIGIN = 0 }
        }
        enum class Color(val rgb: Int) { @Deprecated("") RED(1), GREEN(2) { override fun toString() = "g" }; fun hex() = rgb }
        val anonymous = object : Runnable { override fun run() = Unit }
        fun `spaced name`() = Point::class
        fun interface Callback { fun call() }
        """
            .trimIndent()

    private val javaFile =
        """
        package demo;
        @interface Marker { String value() default ""; }
        public class Store<T> extends Base implements Api {
            private static final int LIMIT = 10, SPARE = 2;
            private final Map<String, T> items = new HashMap<>();
            int gone[], kept[][];
            public Store() { this(LIMIT); }
            @Override public T get(int index) { if (index > 0) { int local = 1; } return null; }
            public <R> List<R> map(Function<T, R> mapper) throws IOException { return List.of(); }
            public Runnable task() { return new Runnable() { public void run() {} }; }
            enum Mode { FAST, SLOW; int weight() { return 1; } }
            record Pair(String left, int right) {}
        }
        """
            .trimIndent()

    @Test
    fun `a Kotlin file names its members, its locals and the traits that hide a use`() {
        assertEquals(
            listOf(
                member("Id", TYPE_ALIAS),
                member("Point", CLASSLIKE),
                member("x", PROPERTY, DATA_COMPONENT),
                member("y", PROPERTY, DATA_COMPONENT),
                member("area", FUNCTION, OVERRIDE),
                local("first", PROPERTY),
                local("square", PROPERTY),
                local("doubled", PROPERTY),
                member("plus", FUNCTION, OPERATOR),
                member("count", PROPERTY, JVM_NAME),
                member("Point", CONSTRUCTOR),
                member("Companion", CLASSLIKE),
                member("ORIGIN", PROPERTY),
                member("Color", CLASSLIKE),
                member("rgb", PROPERTY),
                member("RED", ENUM_ENTRY),
                member("GREEN", ENUM_ENTRY),
                listOf("toString", FUNCTION, true, setOf(OVERRIDE)),
                member("hex", FUNCTION),
                member("anonymous", PROPERTY),
                listOf("run", FUNCTION, true, setOf(OVERRIDE)),
                member("spaced name", FUNCTION),
                member("Callback", CLASSLIKE),
                member("call", FUNCTION),
            ),
            census(kotlinFile),
        )
    }

    @Test
    fun `a parenthesized receiver is a receiver, not a destructuring or an anonymous function`() {
        val text =
            """
            fun (String).gone() = 1
            fun ((Int) -> Unit)?.called() = Unit
            val (String).doubled: Int get() = length * 2
            fun outer() {
                val (left, right) = 1 to 2
                val handler = fun (value: Int) = value
            }
            """
                .trimIndent()

        assertEquals(
            listOf(
                member("gone", FUNCTION),
                member("called", FUNCTION),
                member("doubled", PROPERTY),
                member("outer", FUNCTION),
                local("left", PROPERTY),
                local("right", PROPERTY),
                local("handler", PROPERTY),
            ),
            census(text),
        )
    }

    @Test
    fun `an annotated receiver and a qualified JvmName annotation are read`() {
        val text =
            """
            fun @receiver:Ann String.gone() = 1
            val <T> @receiver:Ann("x") List<T>.size: Int get() = 0
            fun @receiver:[First Second("y")] String.both() = 1
            @kotlin.jvm.JvmName("renamed") fun moved() = 1
            @[JvmName("other")] fun bracketed() = 1
            @Suppress("x") fun kept() = 1
            """
                .trimIndent()

        assertEquals(
            listOf(
                member("gone", FUNCTION),
                member("size", PROPERTY),
                member("both", FUNCTION),
                member("moved", FUNCTION, JVM_NAME),
                member("bracketed", FUNCTION, JVM_NAME),
                member("kept", FUNCTION),
            ),
            census(text),
        )
    }

    @Test
    fun `an annotation before an enum entry is skipped whole, in either language`() {
        val kotlin = "enum class E { @kotlin.Deprecated(\"old\") GONE, @Ann KEPT }\n"
        val java =
            "enum M { @java.lang.Deprecated GONE, @Deprecated(since = \"1\") KEPT; " +
                "@java.lang.Override public String toString() { return \"\"; } }\n"

        assertEquals(
            listOf(member("E", CLASSLIKE), member("GONE", ENUM_ENTRY), member("KEPT", ENUM_ENTRY)),
            census(kotlin),
        )
        assertEquals(
            listOf(
                member("M", CLASSLIKE),
                member("GONE", ENUM_ENTRY),
                member("KEPT", ENUM_ENTRY),
                member("toString", FUNCTION, OVERRIDE),
            ),
            census(java, AffectedLanguage.JAVA),
        )
    }

    @Test
    fun `syntax that the census does not read is marked, and the syntax it reads is not`() {
        val text =
            """
            enum class E { GONE KEPT }
            class A {
                fun gone = 1
                @ fun kept() = 1
            }
            """
                .trimIndent()

        assertEquals(
            listOf(UnreadSyntax.ENUM_ENTRY to 1, UnreadSyntax.DECLARATION to 3, UnreadSyntax.ANNOTATION to 4),
            affectedCensus(text, AffectedLanguage.KOTLIN).unread.map { it.syntax to it.line },
        )
        assertEquals(listOf("E", "GONE", "A", "kept"), affectedCensus(text, AffectedLanguage.KOTLIN).names())
        val legal =
            """
            class Outer {
                val inner = object { fun self() = this@Outer }
                fun each(items: List<Int>) { items.forEach { if (it > 0) return@forEach }; loop@ for (i in items) break@loop }
                val handler = fun Int.(other: Int) = this + other
                val retried = retry@ { 1 }
                @get:JvmName("named") val renamed: Int get() = 1
            }
            """
                .trimIndent()
        assertEquals(emptyList<AffectedCensusUnread>(), affectedCensus(legal, AffectedLanguage.KOTLIN).unread)
        assertEquals(emptyList<AffectedCensusUnread>(), affectedCensus(kotlinFile, AffectedLanguage.KOTLIN).unread)
        assertEquals(emptyList<AffectedCensusUnread>(), affectedCensus(javaFile, AffectedLanguage.JAVA).unread)
    }

    private fun AffectedCensus.names() = declarations.map(AffectedCensusDeclaration::name)

    @Test
    fun `only a companion object without a name is an unnamed companion`() {
        val text = "class Owner { companion object {} }\nclass Other { companion object Companion }\nobject Companion\n"

        assertEquals(
            listOf("Owner" to false, "Companion" to true, "Other" to false, "Companion" to false, "Companion" to false),
            affectedCensus(text, AffectedLanguage.KOTLIN).declarations.map { it.name to it.unnamedCompanion },
        )
    }

    @Test
    fun `comments, strings and templates declare nothing`() {
        val text =
            """
            // fun commented() = 1
            /* outer /* nested fun nested() */ still comment fun hidden() */
            val text = "fun quoted() ${'$'}{ value.let { "fun inner() = ${'$'}it" } }"
            val raw = ""${'"'}
                fun raw() = 1
            ""${'"'}
            val char = '"'
            fun after() = 1
            """
                .trimIndent()

        assertEquals(
            listOf(
                member("text", PROPERTY),
                member("raw", PROPERTY),
                member("char", PROPERTY),
                member("after", FUNCTION),
            ),
            census(text),
        )
    }

    @Test
    fun `a Java file names its types, members, constructors and records`() {

        assertEquals(
            listOf(
                member("Marker", CLASSLIKE),
                member("value", FUNCTION),
                member("Store", CLASSLIKE),
                member("LIMIT", PROPERTY),
                member("SPARE", PROPERTY),
                member("items", PROPERTY),
                member("gone", PROPERTY),
                member("kept", PROPERTY),
                member("Store", CONSTRUCTOR),
                member("get", FUNCTION, OVERRIDE, OPERATOR),
                member("map", FUNCTION),
                member("task", FUNCTION),
                member("Mode", CLASSLIKE),
                member("FAST", ENUM_ENTRY),
                member("SLOW", ENUM_ENTRY),
                member("weight", FUNCTION),
                member("Pair", CLASSLIKE),
                member("left", PROPERTY),
                member("right", PROPERTY),
            ),
            census(javaFile, AffectedLanguage.JAVA),
        )
    }

    @Test
    fun `a use spells the name or an accessor of a property in the other language`() {
        assertEquals(
            setOf("count", "getCount", "setCount"),
            affectedSpellings("count", PROPERTY, AffectedLanguage.KOTLIN),
        )
        assertEquals(setOf("isOpen", "setOpen"), affectedSpellings("isOpen", PROPERTY, AffectedLanguage.KOTLIN))
        assertEquals(setOf("getURL", "url"), affectedSpellings("getURL", FUNCTION, AffectedLanguage.JAVA))
        assertEquals(setOf("setURLText", "urlText"), affectedSpellings("setURLText", FUNCTION, AffectedLanguage.JAVA))
        assertEquals(setOf("isOpen"), affectedSpellings("isOpen", FUNCTION, AffectedLanguage.JAVA))
        assertEquals(setOf("getaway"), affectedSpellings("getaway", FUNCTION, AffectedLanguage.JAVA))
        assertEquals(setOf("count"), affectedSpellings("count", FUNCTION, AffectedLanguage.KOTLIN))
    }

    @Test
    fun `the hunks rebuild the base file only when their added lines are the working tree lines`() {
        val current = listOf("a", "B", "c", "e")
        val edits =
            listOf(
                AffectedEdit("f.kt", 2, listOf("b"), listOf("B")),
                AffectedEdit("f.kt", 3, listOf("d"), emptyList()),
                AffectedEdit("f.kt", 4, listOf("e0", "e1"), listOf("e")),
            )

        assertEquals(listOf("a", "b", "c", "d", "e0", "e1"), affectedBase(current, edits))
        assertEquals(
            listOf("gone"),
            affectedBase(emptyList(), listOf(AffectedEdit("g.kt", 0, listOf("gone"), emptyList()))),
        )
        assertNull(affectedBase(current, listOf(AffectedEdit("f.kt", 2, listOf("b"), listOf("other")))))
        assertNull(affectedBase(current, listOf(AffectedEdit("f.kt", 4, emptyList(), listOf("e", "f")))))
    }

    @Test
    fun `each declaration names the types whose bodies or parameters hold it`() {
        val kotlin =
            """
            class A(val p: Int) {
                fun f() = 1
                class N { fun g() = 2 }
                companion object { val c = 0 }
            }
            fun top() = 0
            """
                .trimIndent()
        val java = "class S {\n    S() {}\n    void m() {}\n    record R(int x) {}\n}\n"

        assertEquals(
            listOf(
                "A" to null,
                "p" to "A",
                "f" to "A",
                "N" to "A",
                "g" to "A.N",
                "Companion" to "A",
                "c" to "A.Companion",
                "top" to null,
            ),
            affectedCensus(kotlin, AffectedLanguage.KOTLIN).declarations.map { it.name to it.owner },
        )
        assertEquals(
            listOf("S" to null, "S" to "S", "m" to "S", "R" to "S", "x" to "S.R"),
            affectedCensus(java, AffectedLanguage.JAVA).declarations.map { it.name to it.owner },
        )
    }
}

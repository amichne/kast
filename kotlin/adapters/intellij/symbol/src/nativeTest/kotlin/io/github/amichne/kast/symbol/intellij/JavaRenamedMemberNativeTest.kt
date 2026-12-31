package io.github.amichne.kast.symbol.intellij

/**
 * Kotlin gives another form to some Java methods: `size()` is a property, and `charAt` is `get`. Each one is still a
 * function of the source with a compiler identity, so it cannot leave a list of functions open.
 */
class JavaRenamedMemberNativeTest : DeclarationFactsNativeFixture() {
    fun testAGetterOfAKotlinPropertyHasFacts() {
        prepare("Bag.java" to BAG, "Table.java" to TABLE, "Text.java" to TEXT)
        assertFacts(
            "size" to "(): kotlin.Int",
            "length" to "(): kotlin.Int",
            "keySet" to "(): kotlin.collections.MutableSet<kotlin.String!>",
            "values" to "(): kotlin.collections.MutableCollection<kotlin.Int!>",
            "entrySet" to
                "(): kotlin.collections.MutableSet<" +
                    "kotlin.collections.MutableMap.MutableEntry<kotlin.String!, kotlin.Int!>>",
        )
    }

    fun testAFunctionWithAnotherKotlinNameHasFacts() {
        prepare("Row.java" to ROW, "Text.java" to TEXT, "Amount.java" to AMOUNT)
        assertFacts(
            "charAt" to "(kotlin.Int): kotlin.Char",
            "remove" to "(kotlin.Int): kotlin.String!",
            "intValue" to "(): kotlin.Int",
            "longValue" to "(): kotlin.Long",
            "floatValue" to "(): kotlin.Float",
            "doubleValue" to "(): kotlin.Double",
            "byteValue" to "(): kotlin.Byte",
            "shortValue" to "(): kotlin.Short",
        )
    }

    private fun assertFacts(vararg expected: Pair<String, String>) {
        assertEquals(expected.toMap(), expected.associate { (name, _) -> name to facts(name).types.text() })
    }

    private companion object {
        const val BAG =
            """
            package sample;
            public abstract class Bag<E> extends java.util.AbstractCollection<E> {
                @Override public int size() { return 0; }
            }
            """

        const val TABLE =
            """
            package sample;
            import java.util.*;
            public abstract class Table extends AbstractMap<String, Integer> {
                @Override public Set<String> keySet() { return Set.of(); }
                @Override public Collection<Integer> values() { return List.of(); }
                @Override public Set<Map.Entry<String, Integer>> entrySet() { return Set.of(); }
            }
            """

        const val ROW =
            """
            package sample;
            public abstract class Row extends java.util.AbstractList<String> {
                @Override public String remove(int index) { return ""; }
            }
            """

        const val TEXT =
            """
            package sample;
            public abstract class Text implements CharSequence {
                @Override public int length() { return 0; }
                @Override public char charAt(int index) { return ' '; }
            }
            """

        const val AMOUNT =
            """
            package sample;
            public class Amount extends Number {
                @Override public int intValue() { return 0; }
                @Override public long longValue() { return 0; }
                @Override public float floatValue() { return 0; }
                @Override public double doubleValue() { return 0; }
                @Override public byte byteValue() { return 0; }
                @Override public short shortValue() { return 0; }
            }
            """
    }
}

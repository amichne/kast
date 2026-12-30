package io.github.amichne.kast.symbol.contract

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Which names Kotlin also reaches through operator syntax, and which accessors Kotlin reads as a property. */
class JavaNameSyntaxTest {
    @Test
    fun `operator and delegate names are conventions`() {
        for (name in
            listOf(
                "plus",
                "get",
                "invoke",
                "compareTo",
                "contains",
                "iterator",
                "equals",
                "getValue",
                "component1",
                "component12",
                "plusAssign",
            )) {
            assertTrue(isKotlinConvention(name, JavaArgumentLimit.None), name)
        }
    }

    @Test
    fun `other names are not conventions`() {
        for (name in listOf("mkdirs", "getName", "component", "component0", "plusOne", "File", "")) {
            assertFalse(isKotlinConvention(name, JavaArgumentLimit.None), name)
        }
    }

    @Test
    fun `operator syntax can call a Java method that has a parameter for each argument`() {
        for ((name, parameters) in
            listOf(
                "get" to 1, // a[i]
                "get" to 2, // a[i, j]
                "set" to 2, // a[i] = x
                "invoke" to 0,
                "compareTo" to 1,
                "not" to 0,
                "iterator" to 0,
                "component2" to 0,
                "getValue" to 2,
                "setValue" to 3,
                // The Java override of an extension or a `suspend` operator has more parameters than Kotlin arguments.
                "component2" to 1,
                "plus" to 2,
                "getValue" to 3,
            )) {
            assertTrue(isKotlinConvention(name, JavaArgumentLimit.AtMost(parameters)), "$name with $parameters")
        }
    }

    @Test
    fun `operator syntax cannot call a Java method with fewer parameters than arguments`() {
        for ((name, parameters) in
            listOf(
                "get" to 0, // Supplier.get()
                "set" to 1, // AtomicReference.set(value)
                "plus" to 0, // BigDecimal.plus()
                "getValue" to 0, // Map.Entry.getValue()
                "getValue" to 1,
                "provideDelegate" to 1,
                "setValue" to 2,
                "mkdirs" to 0,
            )) {
            assertFalse(isKotlinConvention(name, JavaArgumentLimit.AtMost(parameters)), "$name with $parameters")
        }
    }

    @Test
    fun `a property name maps to every accessor Kotlin reads as it`() {
        // Kotlin lowers an all-capital accessor suffix entirely, so getNAME also reads as the property name.
        assertEquals(setOf("getName", "setName", "getNAME", "setNAME"), accessorsNamedAsProperty("name").toSet())
        assertEquals(setOf("getUrl", "setUrl", "getURL", "setURL"), accessorsNamedAsProperty("url").toSet())
        assertTrue("getURLConnection" in accessorsNamedAsProperty("urlConnection"))
        assertTrue("getUrlConnection" in accessorsNamedAsProperty("urlConnection"))
        assertFalse("getURLconnection" in accessorsNamedAsProperty("urlConnection"))
        assertEquals(emptyList<String>(), accessorsNamedAsProperty("File"))
        assertEquals(emptyList<String>(), accessorsNamedAsProperty(""))
    }
}

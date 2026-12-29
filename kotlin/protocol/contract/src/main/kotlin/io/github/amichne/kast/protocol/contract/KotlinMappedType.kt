package io.github.amichne.kast.protocol.contract

/**
 * The library types that Kotlin and Java see under two names.
 *
 * In Kotlin, a value of type `java.util.List` is a `kotlin.collections.List`, and `list.add(x)` calls
 * `kotlin.collections.MutableList.add`. In Java the same call names `java.util.List.add`. So the uses of a function
 * under one of these names never include the calls that the other language makes.
 */
object KotlinMappedType {
    private val lang =
        listOf(
            "Object",
            "String",
            "CharSequence",
            "Throwable",
            "Cloneable",
            "Number",
            "Comparable",
            "Enum",
            "Iterable",
            "Boolean",
            "Character",
            "Byte",
            "Short",
            "Integer",
            "Long",
            "Float",
            "Double",
        )

    private val kotlin =
        listOf(
            "Any",
            "String",
            "CharSequence",
            "Throwable",
            "Cloneable",
            "Number",
            "Comparable",
            "Enum",
            "Annotation",
            "Boolean",
            "Char",
            "Byte",
            "Short",
            "Int",
            "Long",
            "Float",
            "Double",
        )

    /** Kotlin and Java can both name these Java classes, but a call through the Kotlin type names the Kotlin type. */
    private val atomics =
        mapOf(
            "AtomicInt" to "AtomicInteger",
            "AtomicLong" to "AtomicLong",
            "AtomicBoolean" to "AtomicBoolean",
            "AtomicReference" to "AtomicReference",
            "AtomicIntArray" to "AtomicIntegerArray",
            "AtomicLongArray" to "AtomicLongArray",
            "AtomicArray" to "AtomicReferenceArray",
        )

    private val companions =
        listOf("Boolean", "Char", "Byte", "Short", "Int", "Long", "Float", "Double", "String", "Enum")

    private val containers = listOf("Iterator", "Collection", "List", "Set", "ListIterator", "Map")

    private val types: Set<String> = buildSet {
        lang.mapTo(this) { "java.lang.$it" }
        kotlin.mapTo(this) { "kotlin.$it" }
        containers.mapTo(this) { "java.util.$it" }
        for (type in containers + "Iterable") {
            add("kotlin.collections.$type")
            add("kotlin.collections.Mutable$type")
        }
        for ((kotlin, java) in atomics) {
            add("kotlin.concurrent.atomics.$kotlin")
            add("java.util.concurrent.atomic.$java")
        }
        for (type in companions) {
            add("kotlin.$type.Companion")
            add("kotlin.jvm.internal.${type}CompanionObject")
        }
        add("kotlin.Nothing")
        add("java.lang.Void")
        add("java.lang.annotation.Annotation")
        add("java.util.Map.Entry")
        add("kotlin.collections.Map.Entry")
        add("kotlin.collections.MutableMap.MutableEntry")
    }

    /**
     * A function type is `kotlin.Function1` in Kotlin and `kotlin.jvm.functions.Function1` in Java. A type with more
     * than 22 parameters is `kotlin.jvm.functions.FunctionN` in Java.
     */
    private val functions = Regex("""kotlin\.(jvm\.functions\.)?Function(\d+|N)""")

    /** Whether the class with this qualified name has another name in the other language. */
    operator fun contains(qualifiedName: String): Boolean = qualifiedName in types || functions.matches(qualifiedName)
}

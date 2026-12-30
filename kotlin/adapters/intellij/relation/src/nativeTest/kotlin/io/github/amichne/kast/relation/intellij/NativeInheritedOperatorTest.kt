package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.RelationMeaning

/**
 * `Plain` declares functions with the names of operators, but without the `operator` modifier. A type that inherits
 * them beside the operators of `Operators` calls both declarations with operator syntax.
 */
class NativeInheritedOperatorTest : NativeConventionFixture() {
    override val fixtureSdkName = "inherited-operator-jdk"

    fun testAnOperatorOnAMergedMemberNamesTheFunctionWithoutTheModifier() {
        val fixture = conventionFixture(SOURCE)
        for (owner in listOf("Operators", "Plain")) assertEquals(
            owner,
            CALLERS,
            CALLERS.mapValues { (name, _) -> fixture.callers("$owner.$name") },
        )
    }

    /** `Base` holds the body that `based + 1` runs, and only `Operators` has the modifier. */
    fun testAnOperatorNamesTheInheritedBodyOfAClass() {
        assertEquals(listOf("based", "basedNamed"), conventionFixture(SOURCE).callers("Base.plus"))
    }

    /** No type can inherit from `Closed`, and the operators of `Other` are functions of another type. */
    fun testAnOperatorOnAnotherTypeIsNoCall() {
        val fixture = conventionFixture(SOURCE)
        assertEquals(listOf("closed"), fixture.callers("Closed.plus"))
        assertEquals(listOf("other"), fixture.callers("Other.plus"))
    }

    private fun NativeReferenceFixture.callers(name: String): List<String> =
        complete(name, RelationMeaning.Callers).facts.map { it.source.name.value }.sorted()
}

private val CALLERS =
    mapOf(
        "plus" to listOf("added", "bound", "named"),
        "get" to listOf("indexed"),
        "invoke" to listOf("invoked"),
        "component1" to listOf("destructured"),
        "contains" to listOf("contained"),
    )

private val SOURCE =
    """
    package consumer
    interface Operators {
        operator fun plus(other: Int): Int
        operator fun get(index: Int): Int
        operator fun invoke(): Int
        operator fun component1(): Int
        operator fun contains(value: Int): Boolean
    }
    interface Plain {
        fun plus(other: Int): Int
        fun get(index: Int): Int
        fun invoke(): Int
        fun component1(): Int
        fun contains(value: Int): Boolean
    }
    interface Joined : Operators, Plain
    fun added(joined: Joined) = joined + 1
    fun named(joined: Joined) = joined.plus(1)
    fun <T> bound(value: T): Int where T : Joined = value + 1
    fun indexed(joined: Joined) = joined[0]
    fun invoked(joined: Joined) = joined()
    fun destructured(joined: Joined): Int { val (first) = joined; return first }
    fun contained(joined: Joined) = 1 in joined
    interface Adding { operator fun plus(other: Int): Int }
    open class Base { fun plus(other: Int): Int = other }
    class Based : Adding, Base()
    fun based(based: Based) = based + 1
    fun basedNamed(based: Based) = based.plus(1)
    class Closed { fun plus(other: Int): Int = other }
    fun closed(closed: Closed) = closed.plus(1)
    class Other { operator fun plus(other: Int): Int = other }
    fun other(other: Other) = other + 1
    """
        .trimIndent()

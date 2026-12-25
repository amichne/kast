package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationMeaning

/**
 * A generic delegate can produce a value of any type, so it leaves operator searches qualified. A named object whose
 * every use names it has no such value, as in `ServerFilters.ApiKeyAuth { true }`.
 */
class NativeObjectConventionTest : NativeConventionFixture() {
    override val fixtureSdkName = "object-convention-jdk"

    fun testAnObjectNamedAtEveryUseHasCompleteOperatorCalls() {
        val fixture = conventionFixture(SOURCE)
        for (meaning in listOf(RelationMeaning.Callers, RelationMeaning.References)) {
            val auth = fixture.rows("Auth.invoke", meaning)
            assertEquals(meaning.toString(), Rows.Complete(setOf("useAuth", "named")), auth)
            val key = fixture.rows("Filters.ApiKey.invoke", meaning)
            assertEquals(meaning.toString(), Rows.Complete(setOf("useKey")), key)
        }
    }

    fun testACallOfAnObjectValueThatNoNameStatesIsFound() {
        val fixture = conventionFixture(SOURCE)
        for (meaning in listOf(RelationMeaning.Callers, RelationMeaning.References)) {
            // Passed to a generic delegate, returned as `this`, cast to, and given to an extension.
            for ((subject, caller) in PASSED_ON) {
                assertEquals("$subject $meaning", Rows.Complete(setOf(caller)), fixture.rows(subject, meaning))
            }
        }
    }

    fun testACallOfASourceFunctionTypeIsACallOfAnotherInvoke() {
        val fixture = conventionFixture("$SOURCE\n$FUNCTION_TYPE")
        for (meaning in listOf(RelationMeaning.Callers, RelationMeaning.References)) {
            assertEquals(meaning.toString(), Rows.Complete(setOf("useMoney")), fixture.rows("Money.invoke", meaning))
        }
    }

    private sealed interface Rows {
        data class Complete(val names: Set<String>) : Rows

        data object Incomplete : Rows
    }

    private fun NativeReferenceFixture.rows(name: String, meaning: RelationMeaning): Rows =
        when (val read = relation(name, meaning)) {
            is RelationCompilation.Complete -> Rows.Complete(read.batch.facts.map { it.source.name.value }.toSet())
            is RelationCompilation.Qualified -> Rows.Incomplete
            is RelationCompilation.Rejected -> error("Read for $name returned ${read.reason}")
        }
}

private val PASSED_ON =
    mapOf(
        "Leaky.invoke" to "useLeaky",
        "Selfish.invoke" to "useSelfish",
        "Cast.invoke" to "useCast",
        "Extended.invoke" to "useExtended",
        "Money.invoke" to "useMoney",
    )

private val SOURCE =
    """
    package consumer
    fun <T, R> T.let(block: (T) -> R): R = block(this)
    class Bag<T>(val value: T) { operator fun getValue(owner: Any?, property: Any?): T = value }
    object Auth {
        operator fun invoke(validate: (Int) -> Boolean) = validate(1)
        fun named(name: String, validate: (Int) -> Boolean) = Auth { validate(name.length) }
    }
    object Filters { object ApiKey { operator fun invoke(validate: (Int) -> Boolean) = validate(2) } }
    object Leaky { operator fun invoke(validate: (Int) -> Boolean) = validate(3) }
    object Selfish { operator fun invoke(validate: (Int) -> Boolean) = validate(4); fun self() = this }
    object Cast { operator fun invoke(validate: (Int) -> Boolean) = validate(5) }
    object Extended { operator fun invoke(validate: (Int) -> Boolean) = validate(6) }
    class Money { operator fun invoke(index: Int) = index }
    fun useAuth(): Boolean = Auth { true }
    fun useNamedAuth(): Boolean = Auth.named("a") { it > 0 }
    fun useKey(): Boolean = Filters.ApiKey { it > 0 }
    fun useLeaky(): Boolean { val leaked by Bag(Leaky); return leaked { true } }
    fun useSelfish(): Boolean = (Selfish.self()) { true }
    fun useCast(value: Any): Boolean = (value as Cast) { true }
    fun useExtended(): Boolean = Extended.let { it { true } }
    fun useMoney(money: Money): Int { val held by Bag(money); return held(1) }
    """
        .trimIndent()

/** K2 gives `Stage` an `invoke` that has no declaration. */
private val FUNCTION_TYPE =
    """
    fun interface Stage : (Int) -> Int
    fun useStage(stage: Stage, step: (Int) -> Int): Int = stage(step(1)) + stage.invoke(2)
    fun Stage.useReceiver(): Int = this(3)
    """
        .trimIndent()

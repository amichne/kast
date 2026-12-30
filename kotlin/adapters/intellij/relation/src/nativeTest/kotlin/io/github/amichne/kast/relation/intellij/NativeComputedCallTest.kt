package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.RelationBatch
import io.github.amichne.kast.relation.contract.RelationCompilation
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationOccurrence

/** In `f(x)(y)` the outer call has no called name. The `invoke` of the value is its only callee. */
class NativeComputedCallTest : NativeConventionFixture() {
    override val fixtureSdkName = "computed-call-jdk"

    fun testACallOfAComputedValueNamesItsInvokeAndNothingElse() {
        val fixture = conventionFixture(SOURCE)
        val actual = INVOKED.keys.associateWith { fixture.complete(it, RelationMeaning.Callees).targets() }
        assertEquals(INVOKED, actual)
    }

    /** The builtin `invoke` is no source function, so the call leaves an observation at its whole range. */
    fun testACallOfAComputedFunctionValueKeepsTheCallThatRunsIt() {
        val fixture = conventionFixture(SOURCE)
        for ((name, expected) in FUNCTION_VALUES) {
            val batch = fixture.complete(name, RelationMeaning.Callees)
            assertEquals(name, expected.callees, batch.targets())
            val observed = batch.callableObservations.map { it.occurrence.text() }
            assertTrue("$name observed $observed", expected.call in observed)
        }
    }

    fun testACallWhoseInvokeDoesNotFitStaysUnresolved() {
        val fixture = conventionFixture(SOURCE)
        for ((name, call) in UNRESOLVED) {
            val read = fixture.relation(name, RelationMeaning.Callees)
            assertTrue("$name returned $read", read is RelationCompilation.Qualified)
            val batch = (read as RelationCompilation.Qualified).batch
            val unresolved = batch.omissions.single { it.reason == RelationLimitation.UNRESOLVED_TARGET }
            assertEquals(name, listOf(call), unresolved.samples.locations.map { it.text() })
            assertFalse("$name names an invoke that it does not call", "invoke" in batch.targets())
        }
    }

    private fun RelationBatch.targets(): Set<String> = facts.map { it.target.name.value }.toSet()

    private fun RelationOccurrence.text(): String = SOURCE.substring(range.startInclusive, range.endExclusive)
}

private data class FunctionValue(val callees: Set<String>, val call: String)

private val INVOKED: Map<String, Set<String>> =
    mapOf(
        "explicit" to setOf("doubler", "invoke"),
        "chained" to setOf("doubler", "invoke"),
        "parenthesized" to setOf("doubler", "invoke"),
        "qualified" to setOf("made", "invoke"),
        "extension" to setOf("response", "invoke"),
        "branched" to setOf("doubler", "invoke"),
        "receiver" to setOf("invoke"),
        // The lambda runs here, so its own calls are callees too.
        "literal" to setOf("doubler", "invoke"),
    )

private val FUNCTION_VALUES: Map<String, FunctionValue> =
    mapOf(
        "chainedFunction" to FunctionValue(setOf("function"), "function()(1)"),
        "parenthesizedFunction" to FunctionValue(setOf("function"), "(function())(1)"),
        "qualifiedFunction" to FunctionValue(setOf("then"), "filter.then(handler)(1)"),
        "inheritedFunction" to FunctionValue(setOf("then"), "filter.then(filter)(handler)"),
    )

private val UNRESOLVED: Map<String, String> =
    mapOf(
        "wrongArgument" to "doubler()(\"text\")",
        "wrongArgumentParenthesized" to "(doubler())(\"text\")",
        "wrongArgumentQualified" to "box.made()(\"text\")",
        "withoutInvoke" to "Any()(1)",
    )

private val SOURCE =
    """
    package consumer
    typealias Handler = (Int) -> Int
    fun interface Filter : (Handler) -> Handler
    fun Filter.then(next: Handler): Handler = this(next)
    fun Filter.then(next: Filter): Filter = Filter { this(next(it)) }
    class Doubler { operator fun invoke(value: Int): Int = value * 2 }
    class Response
    class Box { fun made(): Doubler = Doubler() }
    operator fun Response.invoke(value: Int): Int = value
    fun doubler(): Doubler = Doubler()
    fun response(): Response = Response()
    fun function(): (Int) -> Int = { it }
    fun explicit(): Int = doubler().invoke(1)
    fun chained(): Int = doubler()(1)
    fun parenthesized(): Int = (doubler())(1)
    fun qualified(box: Box): Int = box.made()(1)
    fun extension(): Int = response()(1)
    fun branched(first: Boolean): Int = (if (first) doubler() else doubler())(1)
    fun Doubler.receiver(): Int = this(1)
    fun literal(): Int = { value: Int -> doubler()(value) }(1)
    fun chainedFunction(): Int = function()(1)
    fun parenthesizedFunction(): Int = (function())(1)
    fun qualifiedFunction(filter: Filter, handler: Handler): Int = filter.then(handler)(1)
    fun inheritedFunction(filter: Filter, handler: Handler): Handler = filter.then(filter)(handler)
    fun wrongArgument(): Int = doubler()("text")
    fun wrongArgumentParenthesized(): Int = (doubler())("text")
    fun wrongArgumentQualified(box: Box): Int = box.made()("text")
    fun withoutInvoke(): Int = Any()(1)
    """
        .trimIndent()

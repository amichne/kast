package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument.FunctionValue
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument.InvokedByCallee
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument.InvokedInPlace
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument.Unproven
import kotlinx.coroutines.runBlocking

/**
 * The compiler inlines a callable reference that it passes to an inline function-type parameter of an inline function,
 * as it inlines a lambda there. Such a reference is a call from the function that encloses the inline call, with the
 * proof model `COMPILER_RESOLVED_STATIC_V1` and no declared effect set. A `noinline` or `crossinline` parameter, a
 * non-inline function, and a stored or returned reference are never inlined, so they stay out of the caller rows. Each
 * case reads the compiler's resolved call and the parameter modifiers; no case reads a function name.
 */
internal class NativeInlineCallableReferenceTest : NativeCallableReferenceFixtureTest() {
    fun testAReferenceToALibraryInlineIterationIsACaller(): Unit = runBlocking {
        assertCredited("fun caller(xs: List<Int>) = xs.forEach(::target)", unit)
    }

    fun testAReferenceToALibraryInlineTransformIsACaller(): Unit = runBlocking {
        assertCredited("fun caller(xs: List<Int>) = xs.map(::target)", value)
    }

    fun testAReferenceToAWorkspaceInlineParameterIsACaller(): Unit = runBlocking {
        val source = "inline fun each(block: (Int) -> Unit) = block(1)\nfun caller() = each(::target)"
        assertCredited(source, unit)
    }

    fun testAReferenceInsideAnInlineLambdaNamesTheEnclosingFunction(): Unit = runBlocking {
        assertCredited("fun caller(xs: List<List<Int>>) = xs.forEach { it.forEach(::target) }", unit)
    }

    fun testABoundReferenceIsACaller(): Unit = runBlocking {
        val targets = "Targets.kt" to "package proof\nclass Proof { fun target(value: Int) {} }\n"
        assertCredited("fun caller(p: proof.Proof, xs: List<Int>) = xs.forEach(p::target)", targets)
    }

    /** A `noinline` parameter is a function object, so the compiler never inlines the reference. The body stores it. */
    fun testANoinlineParameterStaysUnproven(): Unit = runBlocking {
        val source =
            "val registry = mutableListOf<(Int) -> Unit>()\n" +
                "inline fun each(noinline block: (Int) -> Unit) { registry += block }\n" +
                "fun caller() = each(::target)"
        assertUncredited(prepare(caller(source), unit), unproven = true, Unproven::class)
    }

    /** `compareBy` keeps its `crossinline` selector in the comparator it returns. */
    fun testACrossinlineParameterStaysUnproven(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller() = compareBy<Int>(::target)"), value)
        assertUncredited(fixture, unproven = true, Unproven::class)
    }

    fun testANonInlineFunctionStaysUnproven(): Unit = runBlocking {
        val source =
            "val registry = mutableListOf<(Int) -> Unit>()\n" +
                "fun each(block: (Int) -> Unit) { registry += block }\n" +
                "fun caller() = each(::target)"
        assertUncredited(prepare(caller(source), unit), unproven = true, Unproven::class)
    }

    /** The function that a non-inline parameter reaches runs the reference; the enclosing function only passes it. */
    fun testAReferenceANonInlineCalleeRunsIsNotACallOfTheEnclosingFunction(): Unit = runBlocking {
        val source = "fun each(block: (Int) -> Unit) = block(1)\nfun caller() = each(::target)"
        assertUncredited(prepare(caller(source), unit), unproven = false, InvokedByCallee::class)
    }

    /** A nullable function type is never an inline parameter, whatever the function's modifier. */
    fun testANullableInlineParameterIsNotInlined(): Unit = runBlocking {
        val source =
            "val registry = mutableListOf<((Int) -> Unit)?>()\n" +
                "inline fun each(block: ((Int) -> Unit)?) { registry += block }\n" +
                "fun caller() = each(::target)"
        assertUncredited(prepare(caller(source), unit), unproven = true, Unproven::class)
    }

    fun testAReflectionTypedInlineParameterIsNotInlined(): Unit = runBlocking {
        val source =
            "val registry = mutableListOf<kotlin.reflect.KFunction1<Int, Unit>>()\n" +
                "inline fun each(block: kotlin.reflect.KFunction1<Int, Unit>) { registry += block }\n" +
                "fun caller() = each(::target)"
        assertUncredited(prepare(caller(source), unit), unproven = true, Unproven::class)
    }

    fun testAStoredReferenceStaysUnproven(): Unit = runBlocking {
        val source = "val registry = mutableListOf<(Int) -> Unit>()\nfun caller() { registry += ::target }"
        assertUncredited(prepare(caller(source), unit), unproven = true, Unproven::class)
    }

    /** `(::target)(1)` invokes the function object in place; the compiler does not inline it into a call. */
    fun testAReferenceInvokedInPlaceIsListed(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller() = (::target)(1)"), unit)
        assertUncredited(fixture, unproven = false, InvokedInPlace::class)
    }

    fun testAReturnedReferenceIsNotACaller(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller(): (Int) -> Unit = ::target"), unit)
        assertUncredited(fixture, unproven = false, FunctionValue::class)
    }

    fun testAReferenceInATopLevelPropertyKeepsTheAnswerIncomplete(): Unit = runBlocking {
        assertOmitted("val reference = ::target", unit)
    }

    private val unit = "Targets.kt" to "package proof\nfun target(value: Int) {}\n"
    private val value = "Targets.kt" to "package proof\nfun target(value: Int): Int = value\n"
}

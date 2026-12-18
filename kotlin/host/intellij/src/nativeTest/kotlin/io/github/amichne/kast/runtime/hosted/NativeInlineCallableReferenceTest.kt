package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.QueryCallableObservationDocument
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument.FunctionValue
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument.InvokedByCallee
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument.Unproven
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.protocol.contract.originalEvidenceSummaryDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.budget
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.policy
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlin.reflect.KClass
import kotlinx.coroutines.runBlocking

/**
 * The compiler inlines a callable reference that it passes to an inline function-type parameter of an inline function,
 * as it inlines a lambda there. Such a reference is a call from the function that encloses the inline call, with the
 * proof model `COMPILER_RESOLVED_STATIC_V1` and no declared effect set. A `noinline` or `crossinline` parameter, a
 * non-inline function, and a stored or returned reference are never inlined, so they stay out of the caller rows. Each
 * case reads the compiler's resolved call and the parameter modifiers; no case reads a function name.
 */
internal class NativeInlineCallableReferenceTest : NativeDeclaredEffectSetFixtureTest() {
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

    fun testAConstructorReferenceIsACallerOfItsClass(): Unit = runBlocking {
        val targets = "Targets.kt" to "package proof\nclass Target(val value: Int)\n"
        val query = request(name = "Target", kind = QueryDeclarationKindDocument.CLASS)
        assertCredited("fun caller(xs: List<Int>) = xs.map(::Target)", targets, query)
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

    fun testAReturnedReferenceIsNotACaller(): Unit = runBlocking {
        val fixture = prepare(caller("fun caller(): (Int) -> Unit = ::target"), unit)
        assertUncredited(fixture, unproven = false, FunctionValue::class)
    }

    private suspend fun assertCredited(
        source: String,
        targets: Pair<String, String>,
        query: io.github.amichne.kast.protocol.contract.QueryRunRequest = request(),
    ) {
        val fixture = prepare(caller(source), targets)
        val outcome =
            fixture.protocol().execute(request = query, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        val result = (outcome as OperationOutcome.Complete).evidence.payload
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_STATIC_V1, result.question.proofModel.id)
        assertTrue(result.question.proofModel.declaredEffectSets.values.isEmpty())
        val row = result.items.values.single() as QueryResultItemDocument.ExactSymbol
        assertEquals("consumer.caller", (row.signature as CompilerSignatureDocument.Function).qualifiedIdentity.value)
        val connection = row.connections.values.single()
        assertEquals(RelationCallerAttributionDocument.Lexical, connection.attribution)
        val start = callerText(source).indexOf("::") + 2
        assertEquals("The row names the referenced callable", start, connection.occurrence.range.startInclusive.value)
        assertTrue("A credited reference is a caller row, not a callable observation", references(result).isEmpty())
        val summary = checkNotNull(result.originalEvidenceSummaryDocument)
        assertTrue("A credited reference is not listed", summary.callableReferences.listed.values.isEmpty())
    }

    /** The reference keeps its callable observation, which names why it is not a call, and no caller row names it. */
    private suspend fun assertUncredited(
        fixture: NativeScopedTraceFixture,
        unproven: Boolean,
        reason: KClass<out QueryCallableReferenceReasonDocument>,
    ) {
        val protocol = fixture.protocol()
        val result =
            if (unproven) {
                val rejection = assertCallbackGraphUnproven(fixture, request(), protocol)
                assertEquals(QueryCompletionUnprovenReason.CALLBACK_GRAPH_UNPROVEN, rejection.reason)
                val retained = rejection.evidence as QueryCompletionEvidenceDocument.Retained
                val read =
                    protocol.execute(
                        request = retained.readRequest(),
                        lease = fixture.lease,
                        budget = budget,
                        policy = policy,
                    )
                (read as OperationOutcome.Qualified).evidence.payload
            } else {
                val outcome =
                    protocol.execute(request = request(), lease = fixture.lease, budget = budget, policy = policy)
                assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
                (outcome as OperationOutcome.Complete).evidence.payload
            }
        assertTrue("No caller row names an uncredited reference: ${result.items}", result.items.values.isEmpty())
        val observed = references(result).single().occurrence
        // The evidence summary lists the reference where its observation is, with the reason no row credits it.
        val listed = checkNotNull(result.originalEvidenceSummaryDocument).callableReferences.listed.values.single()
        assertEquals(observed.file, listed.file)
        assertEquals(observed.range.startInclusive, listed.start)
        assertTrue("Expected $reason, listed ${listed.reason}", reason.isInstance(listed.reason))
    }

    private fun references(result: QueryRunResult): List<QueryCallableObservationDocument> =
        result.relationObservations.values.flatMap { it.callableObservations.values }

    private fun prepare(caller: Pair<String, String>, targets: Pair<String, String>): NativeScopedTraceFixture =
        prepare(listOf(targets, caller), "stdlib-run-catching.json")

    private fun caller(source: String) = "Caller.kt" to callerText(source)

    private fun callerText(source: String) = "package consumer\nimport proof.*\n$source\n"

    private val unit = "Targets.kt" to "package proof\nfun target(value: Int) {}\n"
    private val value = "Targets.kt" to "package proof\nfun target(value: Int): Int = value\n"
}

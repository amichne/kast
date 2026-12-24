package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackNavigationDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackObservationOrigin
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryStepDocument
import io.github.amichne.kast.protocol.contract.RelationKindDocument
import io.github.amichne.kast.protocol.contract.originalEvidenceSummaryDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * The declaration that holds the lambda does not supply it: a call omits the argument, or a factory returns the lambda.
 * The lambda runs, and no row names who runs it. A callers answer and a callees answer are then not complete: each
 * names the gap `UNSUPPORTED_CALLBACK_SUPPLY`, and neither proves that a call is absent.
 */
internal class NativeForeignLambdaSupplierCallersTest : NativeLambdaCompletenessFixtureTest() {
    fun testAnOmittedArgumentLeavesTheCallersQueryUnproven() = assertUnproven(OMITTED_ARGUMENT)

    fun testAnOmittedArgumentOfAnInlineFunctionLeavesTheCallersQueryUnproven() =
        assertUnproven(
            "inline fun wrapper(block: () -> Int = { proof.target() }): Int = block()\n" +
                "fun entry(): Int = wrapper()\n"
        )

    fun testAReturnedLambdaLeavesTheCallersQueryUnproven() = assertUnproven(RETURNED_LAMBDA)

    fun testAnOmittedArgumentLeavesTheCallersWalkUnproven(): Unit = runBlocking {
        val run = request()
        val related = run.steps.values.single() as QueryStepDocument.Related
        val walk = QueryStepDocument.Walk(RelationKindDocument.CALLERS, expansionScope = related.expansionScope)
        val walked = run.copy(steps = BoundedProtocolList.create(listOf<QueryStepDocument>(walk)).traceRefined())
        val failure = assertCallbackGraphUnproven(fixture(OMITTED_ARGUMENT), walked).callbackGraphFailure
        assertEquals(QueryCallbackObservationOrigin.WALK, failure?.origin)
        assertEquals(UNSUPPORTED_SUPPLY, failure?.cause)
    }

    /** A partial answer only adds rows. The count and the navigation name the call that has no row. */
    fun testAPartialCallersAnswerNamesTheOmittedArgument() = assertPartialAnswerNamesTheGap(OMITTED_ARGUMENT)

    fun testAPartialCallersAnswerNamesTheReturnedLambda() = assertPartialAnswerNamesTheGap(RETURNED_LAMBDA)

    private fun assertPartialAnswerNamesTheGap(source: String): Unit = runBlocking {
        val fixture = fixture(source)
        val result = partialResult(fixture.protocol().run(fixture, partial()))
        assertEquals(emptyList<QueryResultItemDocument>(), result.items.values)
        assertEquals(1, result.originalEvidenceSummaryDocument?.excludedCallbackCalls?.value)
        val navigation =
            result.relationObservations.values.flatMap { it.callbackObservations.values }.single().navigation
        assertEquals(UNSUPPORTED_SUPPLY, (navigation as QueryCallbackNavigationDocument.Unproven).cause)
    }

    /** The retained answer cannot prove an absence, so a set difference and an anti join refuse it on the right. */
    fun testARetainedCallersAnswerIsRefusedAsARightInput() =
        assertRefusedAsARightInput(fixture(OMITTED_ARGUMENT), partial())

    /** `wrapper` runs its default value when a call omits the argument, and no callee row names `target`. */
    fun testAnOmittedArgumentLeavesTheCalleesQueryUnproven(): Unit = runBlocking {
        val failure = assertCallbackGraphUnproven(fixture(OMITTED_ARGUMENT), callees("wrapper")).callbackGraphFailure
        assertEquals(QueryCallbackObservationOrigin.RELATION, failure?.origin)
        assertEquals(UNSUPPORTED_SUPPLY, failure?.cause)
    }

    fun testAReturnedLambdaLeavesTheCalleesQueryUnproven(): Unit = runBlocking {
        val failure = assertCallbackGraphUnproven(fixture(RETURNED_LAMBDA), callees("make")).callbackGraphFailure
        assertEquals(QueryCallbackObservationOrigin.RELATION, failure?.origin)
        assertEquals(UNSUPPORTED_SUPPLY, failure?.cause)
    }

    /** `entry` runs `target` through `wrapper`. A walk that cannot reach `target` must not be complete. */
    fun testAnOmittedArgumentLeavesTheCalleesWalkUnproven(): Unit = runBlocking {
        val run = callees("entry")
        val related = run.steps.values.single() as QueryStepDocument.Related
        val walk = QueryStepDocument.Walk(RelationKindDocument.CALLEES, expansionScope = related.expansionScope)
        val walked = run.copy(steps = BoundedProtocolList.create(listOf<QueryStepDocument>(walk)).traceRefined())
        val failure = assertCallbackGraphUnproven(fixture(OMITTED_ARGUMENT), walked).callbackGraphFailure
        assertEquals(QueryCallbackObservationOrigin.WALK, failure?.origin)
        assertEquals(UNSUPPORTED_SUPPLY, failure?.cause)
    }

    /** The control for callees: no call uses the default value, so `wrapper` never runs `target`. */
    fun testAnUnusedDefaultKeepsItsCompleteCalleesAnswer(): Unit = runBlocking {
        val fixture = fixture(UNUSED_DEFAULT)
        val outcome = fixture.protocol().run(fixture, callees("wrapper"))
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
    }

    /**
     * The control: a call that supplies its own argument leaves the default value without a use. Nothing runs the
     * lambda, so the answer is complete with no caller, and the navigation is proven.
     */
    fun testAnUnusedDefaultKeepsItsCompleteAnswerAndItsProvenNavigation(): Unit = runBlocking {
        val fixture = fixture(UNUSED_DEFAULT)
        val outcome = fixture.protocol().run(fixture, request())
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        val result = (outcome as OperationOutcome.Complete).evidence.payload
        assertEquals(emptyList<QueryResultItemDocument>(), result.items.values)
        assertEquals(1, result.originalEvidenceSummaryDocument?.excludedCallbackCalls?.value)
        val navigation =
            result.relationObservations.values.flatMap { it.callbackObservations.values }.single().navigation
        assertTrue("Expected Proven, received $navigation", navigation is QueryCallbackNavigationDocument.Proven)
    }

    /**
     * A call omits the argument, so the default value is supplied. But the function never invokes its parameter, so
     * nothing runs the lambda. The compiler evidence shows that, and the answer stays complete.
     */
    fun testASuppliedDefaultThatNothingInvokesKeepsItsCompleteCallersAnswer(): Unit = runBlocking {
        val fixture = fixture(NEVER_INVOKED)
        val outcome = fixture.protocol().run(fixture, request())
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        val result = (outcome as OperationOutcome.Complete).evidence.payload
        assertEquals(emptyList<QueryResultItemDocument>(), result.items.values)
    }

    fun testASuppliedDefaultThatNothingInvokesKeepsItsCompleteCalleesAnswer(): Unit = runBlocking {
        val fixture = fixture(NEVER_INVOKED)
        val outcome = fixture.protocol().run(fixture, callees("wrapper"))
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
    }

    /**
     * `Base.run` never invokes its parameter, but an override inherits the default value and can invoke it. A call on
     * the base type can reach the override, so the body of `Base.run` does not show what runs the lambda.
     */
    fun testADefaultOfAnOverridableFunctionLeavesTheCallersQueryUnproven() = assertOverridable(OPEN_BASE)

    /** A call of the override omits the argument too, and takes the default value that the base declares. */
    fun testADefaultThatAnOverrideInheritsLeavesTheCallersQueryUnproven() = assertOverridable(OVERRIDE_CALL)

    private fun assertOverridable(source: String): Unit = runBlocking {
        val failure = assertCallbackGraphUnproven(fixture(source), request()).callbackGraphFailure
        val cause = failure?.cause
        assertTrue("Expected Unresolved, received $cause", cause is QueryCallbackGraphCauseDocument.Unresolved)
        assertEquals(
            listOf(QueryCallbackFlowCauseDocument.OVERRIDABLE_CALLEE),
            (cause as QueryCallbackGraphCauseDocument.Unresolved).obligations.values,
        )
    }

    /** Each read of a `Lazy` value can run its body, and no row names the reader of `client.value`. */
    fun testALazyValueThatAnotherDeclarationReadsLeavesTheCallersQueryUnproven() = assertUnproven(TOP_LEVEL_LAZY)

    /** A local delegate is not a property that a row can name. */
    fun testALocalLazyDelegateLeavesTheCallersQueryUnproven() = assertUnproven(LOCAL_LAZY)

    /** The control: a property delegate names the property as the caller, so the answer stays complete. */
    fun testALazyPropertyDelegateKeepsItsCompleteCallersAnswer(): Unit = runBlocking {
        val fixture = fixture("val client by kotlin.lazy { proof.target() }\n")
        val outcome = fixture.protocol().run(fixture, request())
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        assertEquals(1, (outcome as OperationOutcome.Complete).evidence.payload.items.values.size)
    }

    private companion object {
        const val OMITTED_ARGUMENT =
            "fun wrapper(block: () -> Int = { proof.target() }): Int = block()\n" + "fun entry(): Int = wrapper()\n"
        const val RETURNED_LAMBDA =
            "import proof.target\nfun wrapper(block: () -> Int): Int = block()\n" +
                "fun make(): () -> Int = { target() }\n" +
                "fun entry(): Int = wrapper(make())\n"
        const val UNUSED_DEFAULT =
            "fun wrapper(block: () -> Int = { proof.target() }): Int = block()\n" + "fun entry(): Int = wrapper { 2 }\n"
        const val NEVER_INVOKED =
            "fun wrapper(block: () -> Int = { proof.target() }): Int = 0\n" + "fun entry(): Int = wrapper()\n"
        const val OVERRIDABLE =
            "open class Base { open fun run(block: () -> Int = { proof.target() }): Int = 0 }\n" +
                "class Child : Base() { override fun run(block: () -> Int): Int = block() }\n"
        const val OPEN_BASE = OVERRIDABLE + "fun entry(base: Base): Int = base.run()\n"
        const val TOP_LEVEL_LAZY = "val client = kotlin.lazy { proof.target() }\nfun entry(): Int = client.value\n"
        const val LOCAL_LAZY = "fun entry(): Int { val x by lazy { proof.target() }; return x }\n"
        const val OVERRIDE_CALL = OVERRIDABLE + "fun entry(): Int = Child().run()\n"
    }
}

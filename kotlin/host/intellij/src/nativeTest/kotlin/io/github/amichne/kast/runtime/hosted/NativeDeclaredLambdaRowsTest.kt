package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.module.JavaModuleType
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.query.protocol.CanonicalQueryProtocol
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import io.github.amichne.kast.runtime.hosted.effects.admitDeclaredEffectSets
import io.github.amichne.kast.runtime.hosted.effects.bind
import kotlinx.coroutines.runBlocking

/** A set rule proves who runs a lambda. The callers rows and the callees rows read that rule in the same way. */
internal class NativeDeclaredLambdaRowsTest : NativeLambdaCompletenessFixtureTest() {
    override fun getModuleType() = JavaModuleType.getModuleType()

    /** The rule proves the row. The read of the lambda supply itself applies no rule, so the answer stays partial. */
    fun testAnInPlaceRuleNamesTheCallAsACallee(): Unit = runBlocking {
        val fixture = prepare(LIBRARY_RECEIVER, "mocking.json")
        val (query, protocol) = declared(fixture, callees("stubTarget"))
        val _ = assertCallbackGraphUnproven(fixture, query, protocol)
        val attribution = partialRows(fixture, query, protocol).single { (name) -> name == "target" }.second
        val proof = (attribution as RelationCallerAttributionDocument.CallbackInPlace).proof
        assertEquals("mocking.every", (proof as CallbackInPlaceProofDocument.DeclaredEffect).rule.rule.value)
    }

    /** `run` runs the outer lambda later, and `guard` runs the inner lambda in place, so `run` runs the call. */
    fun testAnInvokerRuleOfAnOuterLambdaNamesTheInvoker(): Unit = runBlocking {
        val fixture = prepare(NESTED_IN_A_STORED_LAMBDA, "steps-nested.json")
        val (query, protocol) = declared(fixture, request())
        val (name, attribution) = completeResult(protocol.run(fixture, query)).rows().single()
        assertEquals("run", name)
        val rule = (attribution as RelationCallerAttributionDocument.CallbackInvoker).rule
        assertEquals("steps.step", rule.rule.value)
    }

    /** `build` only supplies the lambdas, so no row makes `target` its callee, and the answer is not complete. */
    fun testAnInvokerRuleOfAnOuterLambdaNamesNoCallee(): Unit = runBlocking {
        val fixture = prepare(NESTED_IN_A_STORED_LAMBDA, "steps-nested.json")
        val (query, protocol) = declared(fixture, callees("build"))
        val _ = assertCallbackGraphUnproven(fixture, query, protocol)
        assertEquals(setOf("step" to LEXICAL), partialRows(fixture, query, protocol))
    }

    private suspend fun partialRows(
        fixture: NativeScopedTraceFixture,
        query: QueryRunRequest,
        protocol: CanonicalQueryProtocol,
    ): Set<Pair<String, RelationCallerAttributionDocument>> {
        val partial =
            (query as QueryRunRequest.Run).copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)
        return partialResult(protocol.run(fixture, partial)).rows()
    }

    /** [query] with each set of the workspace, and the protocol that applies the bound rules. */
    private suspend fun declared(
        fixture: NativeScopedTraceFixture,
        query: QueryRunRequest.Run,
    ): Pair<QueryRunRequest, CanonicalQueryProtocol> {
        val run = query.copy(declaredEffects = QueryDeclaredEffectSetsDocument.All)
        val selected = (run.admitDeclaredEffectSets(fixture.workspacePath()) as Refinement.Refined).value
        val bound = (selected.bind(project, fixture.lease.workspaceRoot) as Refinement.Refined).value
        return bound.request to fixture.protocol(effects = bound.effects)
    }

    private companion object {
        /** `every` forwards its lambda to a library callable that the compiler cannot see into. */
        val LIBRARY_RECEIVER =
            listOf(
                "Targets.kt" to "package proof\nfun target(): Int = 1\n",
                "Mocking.kt" to
                    "package mocking\nclass Stubbing<T>(val value: T)\nobject Mocking {\n" +
                        "    fun <T> every(block: () -> T): Stubbing<T> =\n" +
                        "        Stubbing(java.util.Optional.empty<T>().orElseGet(block))\n}\n",
                "Caller.kt" to
                    "package consumer\nimport mocking.Mocking\n" +
                        "fun stubTarget() { Mocking.every { proof.target() } }\n",
            )
        val NESTED_IN_A_STORED_LAMBDA =
            listOf(
                "Targets.kt" to "package proof\nfun target(): Int = 1\n",
                "Steps.kt" to
                    "package steps\nclass Steps {\n" +
                        "    private val blocks = mutableListOf<() -> Unit>()\n" +
                        "    fun step(block: () -> Unit) { blocks.add(block) }\n" +
                        "    fun guard(block: () -> Int): Int =\n" +
                        "        java.util.Optional.empty<Int>().orElseGet(block)\n" +
                        "    fun run() { for (block in blocks) block() }\n}\n",
                "Caller.kt" to
                    "package consumer\nimport steps.Steps\n" +
                        "fun build(steps: Steps) { steps.step { steps.guard { proof.target() } } }\n",
            )
    }
}

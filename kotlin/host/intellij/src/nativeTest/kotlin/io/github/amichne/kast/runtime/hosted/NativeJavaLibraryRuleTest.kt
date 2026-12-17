package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleNotAppliedReasonDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractAuthorityDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyInvocationKindDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.budget
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.policy
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * Compiled Java methods that take a SAM-converted lambda, such as `java.util.Objects.requireNonNullElseGet` and
 * `java.util.Optional.orElseGet`. Java declares no contract and no inline modifier, so only a set rule can close when
 * the lambda runs.
 */
internal class NativeJavaLibraryRuleTest : NativeDeclaredEffectSetFixtureTest() {
    /** Each rule binds a Java method, static or member, and the check reports that a query applies it. */
    fun testRulesBindStaticAndMemberJavaMethods(): Unit = runBlocking {
        val fixture = prepare(STATIC_CALLER)
        assertEquals(
            listOf(
                "jdk.requireNonNullElseGet" to
                    DeclaredEffectsCheckRuleBindingDocument.Applies(DeclaredEffectsCheckRuleOriginDocument.LIBRARY),
                "jdk.orElseGet" to
                    DeclaredEffectsCheckRuleBindingDocument.Applies(DeclaredEffectsCheckRuleOriginDocument.LIBRARY),
            ),
            checkedRules(fixture),
        )
    }

    /** A rule on the value parameter binds the method, but no lambda can reach that parameter. */
    fun testARuleOnAJavaValueParameterIsUnproven(): Unit = runBlocking {
        val fixture = prepare(STATIC_CALLER, "jdk-value-parameter.json")
        assertEquals(
            listOf(
                "jdk.requireNonNullElseGet.value" to
                    DeclaredEffectsCheckRuleBindingDocument.NotApplied(
                        DeclaredEffectsCheckRuleOriginDocument.LIBRARY,
                        DeclaredEffectsCheckRuleNotAppliedReasonDocument.NOT_A_FUNCTION_PARAMETER,
                    )
            ),
            checkedRules(fixture),
        )
    }

    /**
     * Without a set, the SAM-converted lambda is a callback that nothing proves the Java method runs, so the answer
     * stays open with the closable cause a rule can close.
     */
    fun testAJavaSupplierStaysUnprovenWithoutAPack(): Unit = runBlocking {
        val fixture = prepare(STATIC_CALLER)
        val protocol = fixture.protocol()
        val retained =
            assertCallbackGraphUnproven(fixture, request(), protocol).evidence
                as QueryCompletionEvidenceDocument.Retained
        val read =
            protocol.execute(request = retained.readRequest(), lease = fixture.lease, budget = budget, policy = policy)
        val flow =
            (read as OperationOutcome.Qualified)
                .evidence
                .payload
                .relationObservations
                .values
                .flatMap { it.callbackObservations.values }
                .single()
                .flow as QueryCallbackFlowDocument.Observed
        assertEquals(
            QueryCallbackBindingDocument.Unavailable(QueryCallbackFlowCauseDocument.EXTERNAL_CALLABLE),
            flow.binding,
        )
        assertEquals(listOf(QueryCallbackFlowCauseDocument.EXTERNAL_CALLABLE), flow.obligations.values)
    }

    /** The static method's rule closes the supplier, and the run reports the rule it applied. */
    fun testAStaticJavaMethodRuleCompletesTheAnswer(): Unit = runBlocking {
        assertApplied(complete(prepare(STATIC_CALLER)), "jdk.requireNonNullElseGet")
    }

    /** The member method's rule closes the supplier, and the run reports the rule it applied. */
    fun testAMemberJavaMethodRuleCompletesTheAnswer(): Unit = runBlocking {
        assertApplied(complete(prepare(MEMBER_CALLER)), "jdk.orElseGet")
    }

    private fun assertApplied(result: QueryRunResult, rule: String) {
        assertEquals(1, result.items.values.size)
        assertEquals(
            listOf("acme-jdk" to listOf(rule)),
            result.question.completion.declaredEffectSets.values.map { set ->
                set.id.value to set.rules.values.map { applied -> applied.id.value }
            },
        )
        val flow =
            result.relationObservations.values.flatMap { it.callbackObservations.values }.single().flow
                as QueryCallbackFlowDocument.Observed
        assertTrue(flow.obligations.values.isEmpty())
        val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
        assertEquals(QueryCallbackDependencyInvocationKindDocument.AT_MOST_ONCE, binding.invocationKind)
        val authority = binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByEffectSet
        assertEquals(rule, authority.rule.rule.value)
    }

    private fun prepare(caller: String, set: String = "jdk-suppliers.json"): NativeScopedTraceFixture =
        prepare(
            listOf("Targets.kt" to "package proof\nfun target() = 1\n", "Caller.kt" to "package consumer\n$caller"),
            set,
        )

    private companion object {
        const val STATIC_CALLER =
            "fun caller(): Int = java.util.Objects.requireNonNullElseGet(null) { proof.target() }\n"
        const val MEMBER_CALLER = "fun caller(): Int = java.util.Optional.empty<Int>().orElseGet { proof.target() }\n"
    }
}

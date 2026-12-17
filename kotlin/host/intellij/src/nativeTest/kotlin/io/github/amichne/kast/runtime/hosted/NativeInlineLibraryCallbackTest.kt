package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleProofDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractAuthorityDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractProvenanceDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyInvocationKindDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryResultItemDocument
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.budget
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.policy
import io.github.amichne.kast.runtime.hosted.NativeDeclaredEffectQuery.request
import kotlinx.coroutines.runBlocking

/**
 * A compiled inline callable without a `callsInPlace` contract. The language forbids it to store a parameter that is
 * neither `noinline` nor `crossinline`, so a query proves the lambda runs in place, as `kast declared-effects check`
 * reports.
 */
internal class NativeInlineLibraryCallbackTest : NativeDeclaredEffectSetFixtureTest() {
    /** `kotlin.runCatching` declares no contract; its inline parameter alone closes the answer, with no set. */
    fun testAContractFreeInlineParameterCompletesWithoutAPack(): Unit = runBlocking {
        val fixture = prepare(caller("runCatching { proof.target() }"))
        val outcome =
            fixture.protocol().execute(request = request(), lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        assertInlineParameterProof((outcome as OperationOutcome.Complete).evidence.payload)
    }

    /** A rule on the same parameter adds nothing: the check and the query both name the compiler proof. */
    fun testARuleOnAnInlineParameterKeepsTheCompilerProof(): Unit = runBlocking {
        val fixture = prepare(caller("runCatching { proof.target() }"))
        assertEquals(
            listOf(
                "stdlib.runCatching" to
                    DeclaredEffectsCheckRuleBindingDocument.CompilerProven(
                        DeclaredEffectsCheckRuleOriginDocument.LIBRARY,
                        DeclaredEffectsCheckRuleProofDocument.INLINE_PARAMETER,
                    )
            ),
            checkedRules(fixture),
        )
        val result = complete(fixture)
        assertInlineParameterProof(result)
        assertEquals(
            listOf("acme-stdlib" to emptyList<String>()),
            result.question.completion.declaredEffectSets.values.map { set ->
                set.id.value to set.rules.values.map { rule -> rule.id.value }
            },
        )
    }

    /** `compareBy` stores its `crossinline` selector in a comparator, so the inline modifier proves nothing. */
    fun testACrossinlineParameterStaysUnproven(): Unit = runBlocking {
        val fixture = prepare(caller("compareBy<Int> { proof.target() }"))
        val protocol = fixture.protocol()
        val rejection = assertCallbackGraphUnproven(fixture, request(), protocol)
        val retained = rejection.evidence as QueryCompletionEvidenceDocument.Retained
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
            listOf(QueryCallbackFlowCauseDocument.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN),
            flow.obligations.values,
        )
    }

    private fun assertInlineParameterProof(result: QueryRunResult) {
        val row = result.items.values.single() as QueryResultItemDocument.ExactSymbol
        assertEquals("consumer.caller", (row.signature as CompilerSignatureDocument.Function).qualifiedIdentity.value)
        assertEquals(
            listOf<RelationCallerAttributionDocument>(RelationCallerAttributionDocument.Lexical),
            row.connections.values.map { it.attribution },
        )
        val flow =
            result.relationObservations.values.flatMap { it.callbackObservations.values }.single().flow
                as QueryCallbackFlowDocument.Observed
        assertTrue(flow.obligations.values.isEmpty())
        val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
        assertEquals(
            "kotlin.runCatching",
            (binding.target.compilerEvidence.signature as CompilerSignatureDocument.Function).qualifiedIdentity.value,
        )
        assertEquals(QueryCallbackDependencyInvocationKindDocument.UNKNOWN, binding.invocationKind)
        val authority = binding.authority as QueryCallbackDependencyContractAuthorityDocument.Binary
        assertEquals(QueryCallbackDependencyContractProvenanceDocument.KOTLIN_INLINE_PARAMETER, authority.provenance)
    }

    private fun prepare(caller: Pair<String, String>): NativeScopedTraceFixture =
        prepare(listOf("Targets.kt" to "package proof\nfun target() = 1\n", caller), "stdlib-run-catching.json")

    private fun caller(expression: String) = "Caller.kt" to "package consumer\nfun caller() = $expression\n"
}

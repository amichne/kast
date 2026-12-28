package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallbackEvidenceClassDocument
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleBindingDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRuleOriginDocument
import io.github.amichne.kast.protocol.contract.InPlaceProofKind
import io.github.amichne.kast.protocol.contract.QueryAcceptedCompletenessDocument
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
import io.github.amichne.kast.protocol.contract.WeakestCallbackEvidenceDocument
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

    /**
     * `kotlin.run` declares a contract on its inline parameter. The language already forbids it to store the lambda, so
     * the answer rests on the parameter and the contract stays its published provenance.
     */
    fun testAContractOnAnInlineParameterRestsOnTheParameter(): Unit = runBlocking {
        val fixture = prepare(caller("run { proof.target() }"))
        val outcome =
            fixture.protocol().execute(request = request(), lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a complete answer, received $outcome", outcome is OperationOutcome.Complete)
        val result = (outcome as OperationOutcome.Complete).evidence.payload
        assertRestsOnTheInlineParameter(result)
        val flow =
            result.relationObservations.values.flatMap { it.callbackObservations.values }.single().flow
                as QueryCallbackFlowDocument.Observed
        val binding = flow.binding as QueryCallbackBindingDocument.DependencyContract
        val authority = binding.authority as QueryCallbackDependencyContractAuthorityDocument.Binary
        assertEquals(QueryCallbackDependencyContractProvenanceDocument.BINARY_CONTRACT, authority.provenance)
    }

    /** A rule on the same parameter adds nothing: the check and the query both name the compiler proof. */
    fun testARuleOnAnInlineParameterKeepsTheCompilerProof(): Unit = runBlocking {
        val fixture = prepare(caller("runCatching { proof.target() }"))
        assertEquals(
            listOf(
                "stdlib.runCatching" to
                    DeclaredEffectsCheckRuleBindingDocument.AlreadyAnswered(
                        DeclaredEffectsCheckRuleOriginDocument.LIBRARY,
                        InPlaceProofKind.INLINE_PARAMETER,
                    )
            ),
            checkedRules(fixture),
        )
        val result = complete(fixture)
        assertInlineParameterProof(result)
        assertEquals(
            listOf("acme-stdlib" to emptyList<String>()),
            result.question.proofModel.declaredEffectSets.values.map { set ->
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

    /** Kotlin puts the lambdas of a `vararg` parameter in an array, so an inline function can store them. */
    fun testAStoredVarargLambdaOfAnInlineLibraryFunctionStaysUnproven(): Unit = runBlocking {
        DeclaredEffectArchive.compile().use { archive ->
            val caller = "Caller.kt" to "package consumer\nfun caller() = effects.keepEach({ proof.target() })\n"
            assertVarargUnproven(prepare(caller, EffectSetLibraries(classes = listOf(archive.jar))))
        }
    }

    fun testAStoredVarargLambdaOfAnInlineWorkspaceFunctionStaysUnproven(): Unit = runBlocking {
        val caller =
            "Caller.kt" to
                "package consumer\nval kept = mutableListOf<() -> Unit>()\n" +
                    "inline fun keepEach(vararg blocks: () -> Unit) { kept.addAll(blocks) }\n" +
                    "fun caller() = keepEach({ proof.target() })\n"
        assertVarargUnproven(prepare(caller))
    }

    /** A partial answer names no caller either, and it states no evidence for a lambda that it could not settle. */
    private suspend fun assertVarargUnproven(fixture: NativeScopedTraceFixture) {
        val _ = assertCallbackGraphUnproven(fixture, request())
        val partial = request().copy(acceptedCompleteness = QueryAcceptedCompletenessDocument.PARTIAL)
        val outcome =
            fixture.protocol().execute(request = partial, lease = fixture.lease, budget = budget, policy = policy)
        assertTrue("Expected a partial answer, received $outcome", outcome is OperationOutcome.Qualified)
        val result = (outcome as OperationOutcome.Qualified).evidence.payload
        assertTrue("Expected no caller row, received ${result.items}", result.items.values.isEmpty())
        assertEquals(WeakestCallbackEvidenceDocument.Unused, result.question.proofModel.weakestCallbackEvidence)
    }

    private fun assertRestsOnTheInlineParameter(result: QueryRunResult) =
        assertEquals(
            WeakestCallbackEvidenceDocument.Weakest(CallbackEvidenceClassDocument.INLINE_PARAMETER),
            result.question.proofModel.weakestCallbackEvidence,
        )

    private fun assertInlineParameterProof(result: QueryRunResult) {
        assertRestsOnTheInlineParameter(result)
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
        assertEquals(QueryCallbackDependencyContractProvenanceDocument.INLINE_PARAMETER, authority.provenance)
    }

    private fun prepare(
        caller: Pair<String, String>,
        libraries: EffectSetLibraries = EffectSetLibraries(),
    ): NativeScopedTraceFixture =
        prepare(
            listOf("Targets.kt" to "package proof\nfun target() = 1\n", caller),
            "stdlib-run-catching.json",
            libraries,
        )

    private fun caller(expression: String) = "Caller.kt" to "package consumer\nfun caller() = $expression\n"
}

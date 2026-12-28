package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Test

/** Only a callers fact examines invocations, and its producer evidence says what the examination found. */
class RelationProducerTest {
    private val fixture = CallbackInvocationFlowFixture()
    private val seed = RelationProducer.Seedable(fixture.range(15, 85), constructor = null)
    private val unseedable = RelationProducer.Unseedable(RelationProducerUnseedable.JAVA_CALL_SITE)

    private val invoker = fixture.endpoint("run", 420, 500, emptyList())
    private val attribution =
        RelationCallerAttribution.CallbackInvoker(
            DeclaredCallbackEffectRuleIdentity(
                DeclaredEffectSetId.parse("acme-steps").value(),
                DeclaredEffectSetVersion.parse(1).value(),
                DeclaredEffectSetDigest.parse("c".repeat(64)).value(),
                DeclaredCallbackEffectRuleId.parse("steps.step").value(),
            )
        )

    @Test
    fun `a callers fact keeps whether its occurrence invokes the subject and why it has no seed`() {
        for (producer in listOf(RelationProducer.Unassessed, RelationProducer.NotInvocation, seed, unseedable)) {
            assertEquals(producer, fact(RelationMeaning.Callers, producer).value().producer)
        }
        assertNotEquals(
            fact(RelationMeaning.Callers, RelationProducer.NotInvocation).value().canonicalProjection(),
            fact(RelationMeaning.Callers, unseedable).value().canonicalProjection(),
        )
    }

    @Test
    fun `invocation evidence outside a callers fact or a seed outside its occurrence is rejected`() {
        for (producer in listOf(RelationProducer.NotInvocation, seed, unseedable)) {
            assertEquals(
                RelationFactFailure.INVOCATION_SCOPE_MISMATCH,
                fact(RelationMeaning.References, producer).failure(),
            )
        }
        val outside = RelationProducer.Seedable(fixture.range(25, 85), constructor = null)
        assertEquals(RelationFactFailure.INVOCATION_SCOPE_MISMATCH, fact(RelationMeaning.Callers, outside).failure())
    }

    @Test
    fun `only a callers fact names a callback edge and the attribution is part of its identity`() {
        val inPlace =
            RelationCallerAttribution.CallbackInPlace(
                CallbackInPlaceProof.CompilerScan,
                CallbackEvidenceClass.SCANNED_BODY,
            )
        assertEquals(
            RelationFactFailure.ATTRIBUTION_MEANING_MISMATCH,
            fact(RelationMeaning.References, RelationProducer.Unassessed, inPlace).failure(),
        )
        val lexical = fact(RelationMeaning.Callers, RelationProducer.NotInvocation).value()
        val callback = fact(RelationMeaning.Callers, RelationProducer.NotInvocation, inPlace).value()
        assertEquals(RelationCallerAttribution.Lexical, lexical.attribution)
        assertEquals(inPlace, callback.attribution)
        assertNotEquals(lexical.canonicalProjection(), callback.canonicalProjection())
        assertNotEquals(lexical, callback)
    }

    @Test
    fun `an invoker row seeds from the lexical owner that contains the invocation`() {
        val owned = seed.copy(owner = fixture.caller)
        assertEquals(owned, fact(RelationMeaning.Callers, owned, attribution, invoker).value().producer)
        // The source does not contain the invocation, so a seed with no owner is outside its caller.
        assertEquals(
            RelationFactFailure.INVOCATION_SCOPE_MISMATCH,
            fact(RelationMeaning.Callers, seed, attribution, invoker).failure(),
        )
        // Only an invoker row names a source other than the lexical owner.
        assertEquals(RelationFactFailure.INVOCATION_SCOPE_MISMATCH, fact(RelationMeaning.Callers, owned).failure())
    }

    @Test
    fun `an invoker accepts the registration proof scope and rejects unrelated scopes`() {
        val request = RelationRequest.start(fixture.target, RelationMeaning.Callers, budget)
        val proof = CallbackEvidenceDomain.forRequest(request)
        val owner = RelationEndpoint.resolve(proof.basis, proof.sources, fixture.caller.evidence).value()
        val supplied = seed.copy(owner = owner)
        assertEquals(supplied, fact(RelationMeaning.Callers, supplied, attribution, invoker).value().producer)
        val foreign = proof.sources.copy(sourceKinds = SymbolSourceKindPolicy.PRODUCTION_ONLY)
        val wrong = seed.copy(owner = RelationEndpoint.resolve(proof.basis, foreign, fixture.caller.evidence).value())
        assertEquals(
            RelationFactFailure.INVOCATION_SCOPE_MISMATCH,
            fact(RelationMeaning.Callers, wrong, attribution, invoker).failure(),
        )
    }

    private fun fact(
        meaning: RelationMeaning,
        producer: RelationProducer,
        attribution: RelationCallerAttribution = RelationCallerAttribution.Lexical,
        source: RelationEndpoint = fixture.caller,
    ): Refinement<RelationFact, RelationFactFailure> =
        RelationFact.create(
            RelationRequest.start(fixture.target, meaning, budget),
            source,
            fixture.target,
            fixture.occurrence(20, 80),
            RelationProvenance.K2_AUTHORED_SOURCE,
            producer,
            attribution,
        )

    private val budget =
        RelationBudget(
            ResourceBudget(
                ResultLimit.parse(8).value(),
                WorkUnitLimit.parse(32).value(),
                ElapsedTimeLimitMillis.parse(1000).value(),
            ),
            RelationByteLimit.parse(100000).value(),
        )
}

private fun <V, F> Refinement<V, F>.value(): V =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error(failure.toString())
    }

private fun <V, F> Refinement<V, F>.failure(): F =
    when (this) {
        is Refinement.Refined -> error("Expected rejection")
        is Refinement.Rejected -> failure
    }

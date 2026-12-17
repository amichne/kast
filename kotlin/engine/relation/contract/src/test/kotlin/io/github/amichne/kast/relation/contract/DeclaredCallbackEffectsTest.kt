package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.fixtures.verifyFixture
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerSymbolIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeclaredCallbackEffectsTest {
    private val fixture = CallbackInvocationFlowFixture()

    @Test
    fun `set primitives refuse values outside their grammar`() {
        assertEquals(DeclaredCallbackEffectFailure.INVALID_PACK_ID, DeclaredEffectSetId.parse("").failure())
        assertEquals(
            DeclaredCallbackEffectFailure.INVALID_PACK_ID,
            DeclaredEffectSetId.parse("-acme").failure(),
        )
        assertEquals(
            DeclaredCallbackEffectFailure.INVALID_PACK_VERSION,
            DeclaredEffectSetVersion.parse(0).failure(),
        )
        assertEquals(
            DeclaredCallbackEffectFailure.INVALID_PACK_DIGEST,
            DeclaredEffectSetDigest.parse("A".repeat(64)).failure(),
        )
        assertEquals(
            DeclaredCallbackEffectFailure.INVALID_PACK_DIGEST,
            DeclaredEffectSetDigest.parse("a".repeat(63)).failure(),
        )
        assertEquals(DeclaredCallbackEffectFailure.INVALID_RULE_ID, DeclaredCallbackEffectRuleId.parse("a b").failure())
    }

    @Test
    fun `an in-place rule cannot declare an unbounded invocation count`() {
        assertEquals(
            DeclaredCallbackEffectFailure.UNBOUNDED_INVOCATION,
            DeclaredCallbackEffect.InPlace.of(CallbackDependencyInvocationKind.ZERO_OR_MORE).failure(),
        )
        for (kind in
            CallbackDependencyInvocationKind.entries - CallbackDependencyInvocationKind.ZERO_OR_MORE) assertEquals(
            kind,
            DeclaredCallbackEffect.InPlace.of(kind).value().invocation,
        )
    }

    @Test
    fun `lookup finds a rule by callable and parameter and nothing else`(): Unit =
        with(fixture) {
            val rule = rule("steps.run", target.evidence.compilerIdentity, position = 1)
            val effects = DeclaredCallbackEffects.of(listOf(rule)).value()
            assertEquals(listOf(rule), effects.bound.toList())
            assertEquals(
                DeclaredCallbackEffectLookup.Declared(rule),
                effects.find(target.evidence.compilerIdentity, ValueArgumentPosition.parse(1).value()),
            )
            assertEquals(
                DeclaredCallbackEffectLookup.Undeclared,
                effects.find(target.evidence.compilerIdentity, ValueArgumentPosition.parse(0).value()),
            )
            assertEquals(
                DeclaredCallbackEffectLookup.Undeclared,
                DeclaredCallbackEffects.None.find(
                    target.evidence.compilerIdentity,
                    ValueArgumentPosition.parse(1).value(),
                ),
            )
        }

    @Test
    fun `two rules on one parameter are refused and both are named`(): Unit =
        with(fixture) {
            val first = rule("steps.run", target.evidence.compilerIdentity, position = 1)
            val second = rule("steps.again", target.evidence.compilerIdentity, position = 1)
            assertEquals(
                DeclaredCallbackEffectDuplicate(first.identity, second.identity),
                DeclaredCallbackEffects.of(listOf(first, second)).failure(),
            )
        }

    @Test
    fun `every later rule on a bound parameter is paired with the first rule there`(): Unit =
        with(fixture) {
            val first = rule("steps.run", target.evidence.compilerIdentity, position = 1)
            val other = rule("steps.other", target.evidence.compilerIdentity, position = 0)
            val second = rule("steps.again", target.evidence.compilerIdentity, position = 1)
            val third = rule("steps.third", target.evidence.compilerIdentity, position = 1)
            assertEquals(
                listOf(
                    DeclaredCallbackEffectDuplicate(first.identity, second.identity),
                    DeclaredCallbackEffectDuplicate(first.identity, third.identity),
                ),
                DeclaredCallbackEffects.duplicates(listOf(first, other, second, third)),
            )
            assertEquals(
                emptyList<DeclaredCallbackEffectDuplicate>(),
                DeclaredCallbackEffects.duplicates(listOf(first)),
            )
        }

    @Test
    fun `a set contract admits a workspace source target and names its rule`(): Unit =
        with(fixture) {
            val rule = rule("steps.run", target.evidence.compilerIdentity, position = 1)
            val contract = fromDeclaredEffect(rule).value()
            assertEquals(CallbackDependencyContractAuthority.DeclaredByEffectSet(rule.identity), contract.authority)
            assertEquals(CallbackDependencyInvocationKind.EXACTLY_ONCE, contract.invocationKind)
            val flow = flow(contract, CallbackInvocationScan.EXHAUSTIVE, emptySet()).value()
            assertTrue(flow.obligations.isEmpty())
            val projection =
                flow.canonicalProjection().verifyFixture(DeclaredCallbackEffectsTest::class.java, "declared-effect")
            assertTrue(projection.contains("DECLARED_BY_PACK"))
            assertTrue(projection.contains("acme-steps"))
            assertTrue(projection.contains("steps.run"))
            assertTrue(projection.contains("c".repeat(64)))
        }

    @Test
    fun `a set contract refuses a target the rule was not bound to, a stored callback, and a bad parameter`(): Unit =
        with(fixture) {
            assertEquals(
                CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT,
                fromDeclaredEffect(rule("steps.run", caller.evidence.compilerIdentity, position = 1)).failure(),
            )
            assertEquals(
                CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT,
                fromDeclaredEffect(
                        rule(
                            "steps.run",
                            target.evidence.compilerIdentity,
                            position = 1,
                            effect =
                                DeclaredCallbackEffect.InvokedBy(
                                    caller.evidence.signature as CanonicalCompilerSignature.Function,
                                    caller.evidence.name,
                                ),
                        )
                    )
                    .failure(),
            )
            assertEquals(
                CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT,
                fromDeclaredEffect(rule("steps.run", target.evidence.compilerIdentity, position = 2)).failure(),
            )
        }

    @Test
    fun `only a contradicted set contract may keep an incomplete scan`(): Unit =
        with(fixture) {
            val contract = fromDeclaredEffect(rule("steps.run", target.evidence.compilerIdentity, position = 1)).value()
            val contradicted =
                setOf(
                    CallbackInvocationFlowCause.STORED_CALLBACK,
                    CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED,
                )
            assertEquals(
                contradicted,
                flow(contract, CallbackInvocationScan.INCOMPLETE, contradicted).value().obligations,
            )
            assertEquals(
                CallbackInvocationFlowFailure.INVALID_SCAN_PROOF,
                flow(contract, CallbackInvocationScan.INCOMPLETE, setOf(CallbackInvocationFlowCause.STORED_CALLBACK))
                    .failure(),
            )
            val binary =
                CallbackDependencyContract.fromCompiler(
                        lease.identity,
                        occurrence(20, 80),
                        supplyingOwner,
                        external(),
                        ValueArgumentPosition.parse(1).value(),
                        DependencyClassDigest.parse("ab".repeat(32)).value(),
                        CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
                        CallbackDependencyInvocationKind.EXACTLY_ONCE,
                    )
                    .value()
            assertEquals(
                CallbackInvocationFlowFailure.INVALID_SCAN_PROOF,
                flow(binary, CallbackInvocationScan.INCOMPLETE, contradicted).failure(),
            )
        }

    private fun rule(
        id: String,
        callable: CompilerSymbolIdentity,
        position: Int,
        effect: DeclaredCallbackEffect =
            DeclaredCallbackEffect.InPlace.of(CallbackDependencyInvocationKind.EXACTLY_ONCE).value(),
    ) =
        DeclaredCallbackEffectRule(
            identity =
                DeclaredCallbackEffectRuleIdentity(
                    set = DeclaredEffectSetId.parse("acme-steps").value(),
                    version = DeclaredEffectSetVersion.parse(1).value(),
                    digest = DeclaredEffectSetDigest.parse("c".repeat(64)).value(),
                    rule = DeclaredCallbackEffectRuleId.parse(id).value(),
                ),
            callable = callable,
            position = ValueArgumentPosition.parse(position).value(),
            effect = effect,
        )

    private fun CallbackInvocationFlowFixture.fromDeclaredEffect(rule: DeclaredCallbackEffectRule) =
        CallbackDependencyContract.fromDeclaredEffect(
            lease.identity,
            occurrence(20, 80),
            supplyingOwner,
            target.evidence,
            rule,
        )

    private fun CallbackInvocationFlowFixture.external() =
        io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence.fromBoundary(
                io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity.External(
                    io.github.amichne.kast.symbol.contract.DetachedVirtualFileUrl.parse(
                            "jar:///library.jar!/fixture/Boundary.class"
                        )
                        .value()
                ),
                210,
                400,
                target.evidence.name.value,
                "fixture.nativeBoundary",
                target.evidence.kind,
                target.evidence.signature,
            )
            .value()

    private fun CallbackInvocationFlowFixture.flow(
        contract: CallbackDependencyContract,
        scan: CallbackInvocationScan,
        obligations: Set<CallbackInvocationFlowCause>,
    ) =
        CallbackInvocationFlow.fromCompiler(
            lease.identity,
            body,
            CallbackBindingEvidence.DependencyContract(contract),
            emptyList(),
            obligations,
            scan,
        )
}

private fun <Value> Refinement<Value, *>.value(): Value = (this as Refinement.Refined).value

private fun <Failure> Refinement<*, Failure>.failure(): Failure = (this as Refinement.Rejected).failure

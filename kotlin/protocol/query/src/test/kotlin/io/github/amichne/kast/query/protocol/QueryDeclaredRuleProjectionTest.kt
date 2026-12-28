package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.CallbackEvidenceClassDocument
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractAuthorityDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEvidenceDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
import io.github.amichne.kast.protocol.contract.WeakestCallbackEvidenceDocument
import io.github.amichne.kast.query.contract.QueryRelationObservation
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.relation.contract.CallbackBindingEvidence
import io.github.amichne.kast.relation.contract.CallbackDeclaredInvoker
import io.github.amichne.kast.relation.contract.CallbackDependencyContract
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.CallbackInvocationFlow
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRule
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleId
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleIdentity
import io.github.amichne.kast.relation.contract.DeclaredEffectSetDigest
import io.github.amichne.kast.relation.contract.DeclaredEffectSetId
import io.github.amichne.kast.relation.contract.DeclaredEffectSetVersion
import io.github.amichne.kast.relation.contract.RelationCallableBody
import io.github.amichne.kast.relation.contract.ValueArgumentPosition
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/** A set contract keeps its exact rule through projection, and an answer that used it names it in its basis. */
internal class QueryDeclaredRuleProjectionTest : CompleteOnlyCallbackQueryCase() {
    @Test
    fun `a set contract projects its rule and a workspace target`() {
        val flow = declaredEffectFlow(emptySet())
        val projected =
            (CallbackProjection(fixture.references, fixture.authority).flow(flow) as QueryCallbackFlowDocument.Observed)
                .binding as QueryCallbackBindingDocument.DependencyContract
        val authority = projected.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByEffectSet
        assertEquals(listOf("acme-steps", "1", "c".repeat(64), "steps.run"), authority.rule.parts())
        assertEquals(wrapperEvidence().compilerIdentity.value, projected.target.compilerEvidence.identity.value)
    }

    @Test
    fun `an answer names each rule its evidence used once, with the declaration and its origin`() {
        val observation = observation(true, flow = { declaredEffectFlow(emptySet()) })
        val answer =
            QueryResult(
                    QueryRows.Symbols.of(emptyList()),
                    emptyList(),
                    relationObservations = listOf(observation, observation),
                )
                .callbackEvidence()
        assertEquals(CallbackEvidenceClassDocument.DECLARED_RULE, answer.weakest())
        val use = answer.ruleUses.single()
        assertEquals(listOf("acme-steps", "1", "c".repeat(64), "steps.run"), use.rule.parts())
        assertEquals("steps.run", use.applied.id.value)
        assertEquals("sample.wrapper(()->Unit)", use.applied.declaration.value)
        assertEquals(QueryAppliedCallbackEffectOriginDocument.Workspace, use.applied.origin)
    }

    @Test
    fun `a contradicted rule stays visible in its evidence and is not an applied rule`() {
        val contradicted =
            setOf(CallbackInvocationFlowCause.STORED_CALLBACK, CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED)
        val projected =
            CallbackProjection(fixture.references, fixture.authority).flow(declaredEffectFlow(contradicted))
                as QueryCallbackFlowDocument.Observed
        assertEquals(
            listOf("STORED_CALLBACK", "DECLARED_EFFECT_CONTRADICTED"),
            projected.obligations.values.map { it.name },
        )
        val binding = projected.binding as QueryCallbackBindingDocument.DependencyContract
        assertEquals(
            "steps.run",
            (binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByEffectSet).rule.rule.value,
        )
        val observation = observation(true, contradicted, flow = { declaredEffectFlow(contradicted) })
        assertEquals(
            emptyList<Any>(),
            QueryResult(QueryRows.Symbols.of(emptyList()), emptyList(), relationObservations = listOf(observation))
                .callbackEvidence()
                .ruleUses,
        )
    }

    @Test
    fun `an answer without set contracts names no rule`() {
        val answer = answer(observation(true))
        assertEquals(emptyList<Any>(), answer.ruleUses)
        assertEquals(CallbackEvidenceClassDocument.SCANNED_BODY, answer.weakest())
    }

    /** One composed answer: a scanned body is strong evidence, and one rule in the same answer weakens the whole. */
    @Test
    fun `an answer is as weak as its weakest callback in each order`() {
        val scanned = observation(true)
        val declared = observation(true, flow = { declaredEffectFlow(emptySet()) })
        assertEquals(CallbackEvidenceClassDocument.DECLARED_RULE, answer(scanned, declared).weakest())
        assertEquals(CallbackEvidenceClassDocument.DECLARED_RULE, answer(declared, scanned).weakest())
    }

    @Test
    fun `an answer that used no callback states no class`() {
        assertEquals(WeakestCallbackEvidenceDocument.Unused, answer().weakest)
    }

    private fun answer(vararg observations: QueryRelationObservation) =
        QueryResult(
                QueryRows.Symbols.of(emptyList()),
                emptyList(),
                relationObservations = observations.toList(),
            )
            .callbackEvidence()

    private fun QueryCallbackEvidenceDocument.weakest(): CallbackEvidenceClassDocument =
        assertInstanceOf(WeakestCallbackEvidenceDocument.Weakest::class.java, weakest).evidence

    /** An invoker binding projects the member it names, and an answer that used it names its rule once. */
    @Test
    fun `an invoker rule projects its member and is a use only when it closes the answer`() {
        val projected =
            (CallbackProjection(fixture.references, fixture.authority).flow(invokerFlow(emptySet()))
                    as QueryCallbackFlowDocument.Observed)
                .binding as QueryCallbackBindingDocument.DeclaredInvoker
        assertEquals(runnerEvidence().compilerIdentity.value, projected.invoker.compilerEvidence.identity.value)
        assertEquals("run", projected.invoker.name.value)
        assertEquals("jar:///steps.jar!/sample/Steps.class", projected.invoker.file.value)
        assertEquals(listOf("acme-steps", "1", "c".repeat(64), "steps.step"), projected.rule.parts())
        val use =
            QueryResult(
                    QueryRows.Symbols.of(emptyList()),
                    emptyList(),
                    relationObservations = listOf(observation(true, flow = { invokerFlow(emptySet()) })),
                )
                .callbackEvidence()
                .ruleUses
                .single()
        assertEquals("steps.step", use.applied.id.value)
        assertEquals("sample.wrapper(()->Unit)", use.applied.declaration.value)
        val contradicted = setOf(CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED)
        assertEquals(
            emptyList<Any>(),
            QueryResult(
                    QueryRows.Symbols.of(emptyList()),
                    emptyList(),
                    relationObservations =
                        listOf(observation(true, contradicted, flow = { invokerFlow(contradicted) })),
                )
                .callbackEvidence()
                .ruleUses,
        )
    }

    private fun invokerFlow(obligations: Set<CallbackInvocationFlowCause>): CallbackInvocationFlowRead {
        val source = (boundFlow() as CallbackInvocationFlowRead.Observed).flow
        val target = wrapperEvidence()
        val invoker = runnerEvidence()
        val rule =
            DeclaredCallbackEffectRule(
                DeclaredCallbackEffectRuleIdentity(
                    DeclaredEffectSetId.parse("acme-steps").refined(),
                    DeclaredEffectSetVersion.parse(1).refined(),
                    DeclaredEffectSetDigest.parse("c".repeat(64)).refined(),
                    DeclaredCallbackEffectRuleId.parse("steps.step").refined(),
                ),
                target.compilerIdentity,
                ValueArgumentPosition.parse(0).refined(),
                DeclaredCallbackEffect.InvokedBy(
                    invoker.signature as CanonicalCompilerSignature.Function,
                    invoker.name,
                ),
            )
        val binding =
            CallbackDeclaredInvoker.fromDeclaredEffect(
                    fixture.authority.identity,
                    occurrence(0, 5),
                    RelationCallableBody.Named.fromCompiler(
                            io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence.fromSelector(
                                fixture.selector
                            )
                        )
                        .refined(),
                    target,
                    invoker,
                    rule,
                )
                .refined()
        return CallbackInvocationFlowRead.Observed(
            CallbackInvocationFlow.fromCompiler(
                    fixture.authority.identity,
                    source.body,
                    CallbackBindingEvidence.DeclaredInvoker(binding),
                    emptyList(),
                    obligations,
                    if (obligations.isEmpty()) CallbackInvocationScan.EXHAUSTIVE else CallbackInvocationScan.INCOMPLETE,
                )
                .refined()
        )
    }

    private fun runnerEvidence() =
        io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence.fromBoundary(
                io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity.External(
                    io.github.amichne.kast.symbol.contract.DetachedVirtualFileUrl.parse(
                            "jar:///steps.jar!/sample/Steps.class"
                        )
                        .refined()
                ),
                10,
                40,
                "run",
                "sample.Steps.run",
                io.github.amichne.kast.symbol.contract.CompilerSymbolKind.FUNCTION,
                CanonicalCompilerSignature.function(
                        "sample.Steps.run",
                        null,
                        emptyList(),
                        emptyList(),
                        0,
                    )
                    .refined(),
            )
            .refined()

    private fun declaredEffectFlow(obligations: Set<CallbackInvocationFlowCause>): CallbackInvocationFlowRead {
        val source = (boundFlow() as CallbackInvocationFlowRead.Observed).flow
        val target = wrapperEvidence()
        val rule =
            DeclaredCallbackEffectRule(
                DeclaredCallbackEffectRuleIdentity(
                    DeclaredEffectSetId.parse("acme-steps").refined(),
                    DeclaredEffectSetVersion.parse(1).refined(),
                    DeclaredEffectSetDigest.parse("c".repeat(64)).refined(),
                    DeclaredCallbackEffectRuleId.parse("steps.run").refined(),
                ),
                target.compilerIdentity,
                ValueArgumentPosition.parse(0).refined(),
                DeclaredCallbackEffect.InPlace.of(CallbackDependencyInvocationKind.EXACTLY_ONCE).refined(),
            )
        val contract =
            CallbackDependencyContract.fromDeclaredEffect(
                    fixture.authority.identity,
                    occurrence(0, 5),
                    RelationCallableBody.Named.fromCompiler(
                            io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence.fromSelector(
                                fixture.selector
                            )
                        )
                        .refined(),
                    target,
                    rule,
                )
                .refined()
        return CallbackInvocationFlowRead.Observed(
            CallbackInvocationFlow.fromCompiler(
                    fixture.authority.identity,
                    source.body,
                    CallbackBindingEvidence.DependencyContract(contract),
                    emptyList(),
                    obligations,
                    if (obligations.isEmpty()) CallbackInvocationScan.EXHAUSTIVE else CallbackInvocationScan.INCOMPLETE,
                )
                .refined()
        )
    }

    private fun io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument.parts() =
        listOf(set.value, version.value.toString(), sha256.value, rule.value)
}

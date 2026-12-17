package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractAuthorityDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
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
        val uses =
            QueryResult(
                    QueryRows.Symbols.of(emptyList()),
                    emptyList(),
                    relationObservations = listOf(observation, observation),
                )
                .declaredRuleUses()
        val use = uses.single()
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
                .declaredRuleUses(),
        )
    }

    @Test
    fun `an answer without set contracts names no rule`() {
        assertEquals(
            emptyList<Any>(),
            QueryResult(
                    QueryRows.Symbols.of(emptyList()),
                    emptyList(),
                    relationObservations = listOf(observation(true)),
                )
                .declaredRuleUses(),
        )
    }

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
                .declaredRuleUses()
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
                .declaredRuleUses(),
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

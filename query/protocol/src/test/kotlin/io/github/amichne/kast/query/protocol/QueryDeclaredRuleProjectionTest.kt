package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractAuthorityDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowDocument
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRows
import io.github.amichne.kast.relation.contract.CallbackBindingEvidence
import io.github.amichne.kast.relation.contract.CallbackDependencyContract
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.CallbackInvocationFlow
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffect
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackDigest
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackId
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectPackVersion
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRule
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleId
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleIdentity
import io.github.amichne.kast.relation.contract.RelationCallableBody
import io.github.amichne.kast.relation.contract.ValueArgumentPosition
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A pack contract keeps its exact rule through projection, and an answer that used it names it in its basis. */
internal class QueryDeclaredRuleProjectionTest : CompleteOnlyCallbackQueryCase() {
    @Test
    fun `a pack contract projects its rule and a workspace target`() {
        val flow = packFlow(emptySet())
        val projected =
            (CallbackProjection(fixture.references, fixture.authority).flow(flow) as QueryCallbackFlowDocument.Observed)
                .binding as QueryCallbackBindingDocument.DependencyContract
        val authority = projected.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByPack
        assertEquals(listOf("acme-steps", "1", "c".repeat(64), "steps.run"), authority.rule.parts())
        assertEquals(wrapperEvidence().compilerIdentity.value, projected.target.compilerEvidence.identity.value)
    }

    @Test
    fun `an answer names each rule its evidence used once, with the declaration and its origin`() {
        val observation = observation(true, flow = { packFlow(emptySet()) })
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
            setOf(CallbackInvocationFlowCause.STORED_CALLBACK, CallbackInvocationFlowCause.PACK_RULE_CONTRADICTED)
        val projected =
            CallbackProjection(fixture.references, fixture.authority).flow(packFlow(contradicted))
                as QueryCallbackFlowDocument.Observed
        assertEquals(
            listOf("STORED_CALLBACK", "PACK_RULE_CONTRADICTED"),
            projected.obligations.values.map { it.name },
        )
        val binding = projected.binding as QueryCallbackBindingDocument.DependencyContract
        assertEquals(
            "steps.run",
            (binding.authority as QueryCallbackDependencyContractAuthorityDocument.DeclaredByPack).rule.rule.value,
        )
        val observation = observation(true, contradicted, flow = { packFlow(contradicted) })
        assertEquals(
            emptyList<Any>(),
            QueryResult(QueryRows.Symbols.of(emptyList()), emptyList(), relationObservations = listOf(observation))
                .declaredRuleUses(),
        )
    }

    @Test
    fun `an answer without pack contracts names no rule`() {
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

    private fun packFlow(obligations: Set<CallbackInvocationFlowCause>): CallbackInvocationFlowRead {
        val source = (boundFlow() as CallbackInvocationFlowRead.Observed).flow
        val target = wrapperEvidence()
        val rule =
            DeclaredCallbackEffectRule(
                DeclaredCallbackEffectRuleIdentity(
                    DeclaredCallbackEffectPackId.parse("acme-steps").refined(),
                    DeclaredCallbackEffectPackVersion.parse(1).refined(),
                    DeclaredCallbackEffectPackDigest.parse("c".repeat(64)).refined(),
                    DeclaredCallbackEffectRuleId.parse("steps.run").refined(),
                ),
                target.compilerIdentity,
                ValueArgumentPosition.parse(0).refined(),
                DeclaredCallbackEffect.InPlace.of(CallbackDependencyInvocationKind.EXACTLY_ONCE).refined(),
            )
        val contract =
            CallbackDependencyContract.fromPack(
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
        listOf(pack.value, version.value.toString(), sha256.value, rule.value)
}

package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertSame
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Explicit compiler facts prove graph admission; these cases do not establish native resolution or activation. */
class DependencyStaticCallbackGraphTest {
    private val fixture = CallbackInvocationFlowFixture()

    @Test
    fun `dependency contract graph preserves provenance and excludes dependency nodes`(): Unit =
        with(fixture) {
            val external =
                CompilerGroundedSymbolEvidence.fromBoundary(
                        SymbolDiscoveryFileIdentity.External(
                            io.github.amichne.kast.symbol.contract.DetachedVirtualFileUrl.parse(
                                    "jar:///stdlib.jar!/kotlin/StandardKt.class"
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
            val binding =
                CallbackDependencyContract.fromCompiler(
                        lease.identity,
                        occurrence(20, 80),
                        supplyingOwner,
                        external,
                        ValueArgumentPosition.parse(1).value(),
                        DependencyClassDigest.parse("a".repeat(64)).value(),
                        CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
                        CallbackDependencyInvocationKind.EXACTLY_ONCE,
                    )
                    .value()
            val flow =
                CallbackInvocationFlow.fromCompiler(
                        lease.identity,
                        body,
                        CallbackBindingEvidence.DependencyContract(binding),
                        emptyList(),
                        emptySet(),
                        CallbackInvocationScan.EXHAUSTIVE,
                    )
                    .value()
            val graph = CompleteStaticCallbackGraph.admit(observation(flow)).value()
            assertEquals(
                listOf(StaticCallbackEdge.DependencyContractInvoke::class, StaticCallbackEdge.BodyTarget::class),
                graph.edges.map { it::class },
            )
            assertSame(binding, (graph.edges.first() as StaticCallbackEdge.DependencyContractInvoke).evidence)
            assertEquals(3, graph.nodes.size)
            assertTrue(graph.nodes.none { it is StaticCallbackNode.Formal })
            assertEquals(body, (graph.edges.last() as StaticCallbackEdge.BodyTarget).source.body)
        }

    /** The invoker is evidence on the edge, not a node, so a library member leaves the graph inside the workspace. */
    @Test
    fun `declared invoker graph keeps a library invoker as evidence`(): Unit =
        with(fixture) {
            val invoker = libraryInvoker()
            val binding = declaredInvoker(invoker).value()
            val graph = CompleteStaticCallbackGraph.admit(observation(invokerFlow(binding).value())).value()
            assertEquals(
                listOf(StaticCallbackEdge.DeclaredInvokerSupply::class, StaticCallbackEdge.BodyTarget::class),
                graph.edges.map { it::class },
            )
            val supply = graph.edges.first() as StaticCallbackEdge.DeclaredInvokerSupply
            assertSame(binding, supply.evidence)
            assertEquals(invoker, supply.evidence.invoker)
            assertEquals(supplyingOwner, supply.source.callable)
            assertTrue(graph.nodes.none { it is StaticCallbackNode.Named && it.callable.file == invoker.file })
        }

    @Test
    fun `declared invoker rejects a rule that names another effect, member, or parameter`(): Unit =
        with(fixture) {
            val invoker = libraryInvoker()
            val inPlace = DeclaredCallbackEffect.InPlace.of(CallbackDependencyInvocationKind.EXACTLY_ONCE).value()
            val otherMember =
                DeclaredCallbackEffect.InvokedBy(
                    target.evidence.signature as CanonicalCompilerSignature.Function,
                    invoker.name,
                )
            listOf(
                    invokerRule(effect = inPlace),
                    invokerRule(effect = otherMember),
                    invokerRule(
                        effect =
                            DeclaredCallbackEffect.InvokedBy(
                                invoker.signature as CanonicalCompilerSignature.Function,
                                target.evidence.name,
                            )
                    ),
                    invokerRule(position = 2, invoker = invoker),
                )
                .forEach { rule ->
                    assertEquals(
                        CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT,
                        declaredInvoker(invoker, rule).failure(),
                    )
                }
            assertEquals(
                CallbackInvocationFlowFailure.INVOCATION_OUTSIDE_OWNER,
                CallbackDeclaredInvoker.fromPack(
                        lease.identity,
                        occurrence(5_000, 5_010),
                        supplyingOwner,
                        target.evidence,
                        invoker,
                        invokerRule(invoker = invoker),
                    )
                    .failure(),
            )
        }

    /** A refuted rule keeps its binding and names the contradiction; the graph stays unresolved. */
    @Test
    fun `contradicted declared invoker is admitted evidence but no graph`(): Unit =
        with(fixture) {
            val binding = declaredInvoker(libraryInvoker()).value()
            val flow =
                invokerFlow(
                        binding,
                        setOf(
                            CallbackInvocationFlowCause.STORED_CALLBACK,
                            CallbackInvocationFlowCause.PACK_RULE_CONTRADICTED,
                        ),
                        CallbackInvocationScan.INCOMPLETE,
                    )
                    .value()
            assertTrue(CompleteStaticCallbackGraph.admit(observation(flow)) is Refinement.Rejected)
            assertEquals(
                CallbackInvocationFlowFailure.INVALID_SCAN_PROOF,
                invokerFlow(
                        binding,
                        setOf(CallbackInvocationFlowCause.STORED_CALLBACK),
                        CallbackInvocationScan.INCOMPLETE,
                    )
                    .failure(),
            )
        }

    private fun CallbackInvocationFlowFixture.libraryInvoker() =
        CompilerGroundedSymbolEvidence.fromBoundary(
                SymbolDiscoveryFileIdentity.External(
                    io.github.amichne.kast.symbol.contract.DetachedVirtualFileUrl.parse(
                            "jar:///steps.jar!/steps/Steps.class"
                        )
                        .value()
                ),
                10,
                40,
                "run",
                "steps.Steps.run",
                target.evidence.kind,
                CanonicalCompilerSignature.function(
                        rawQualifiedIdentity = "steps.Steps.run",
                        rawReceiverType = null,
                        rawContextReceiverTypes = emptyList(),
                        rawValueParameterTypes = emptyList(),
                        rawTypeParameterCount = 0,
                    )
                    .value(),
            )
            .value()

    private fun CallbackInvocationFlowFixture.invokerRule(
        position: Int = 1,
        invoker: CompilerGroundedSymbolEvidence = libraryInvoker(),
        effect: DeclaredCallbackEffect =
            DeclaredCallbackEffect.InvokedBy(invoker.signature as CanonicalCompilerSignature.Function, invoker.name),
    ) =
        DeclaredCallbackEffectRule(
            identity =
                DeclaredCallbackEffectRuleIdentity(
                    pack = DeclaredCallbackEffectPackId.parse("acme-steps").value(),
                    version = DeclaredCallbackEffectPackVersion.parse(1).value(),
                    digest = DeclaredCallbackEffectPackDigest.parse("c".repeat(64)).value(),
                    rule = DeclaredCallbackEffectRuleId.parse("steps.step").value(),
                ),
            callable = target.evidence.compilerIdentity,
            position = ValueArgumentPosition.parse(position).value(),
            effect = effect,
        )

    private fun CallbackInvocationFlowFixture.declaredInvoker(
        invoker: CompilerGroundedSymbolEvidence,
        rule: DeclaredCallbackEffectRule = invokerRule(invoker = invoker),
    ) =
        CallbackDeclaredInvoker.fromPack(
            lease.identity,
            occurrence(20, 80),
            supplyingOwner,
            target.evidence,
            invoker,
            rule,
        )

    private fun CallbackInvocationFlowFixture.invokerFlow(
        binding: CallbackDeclaredInvoker,
        obligations: Set<CallbackInvocationFlowCause> = emptySet(),
        scan: CallbackInvocationScan = CallbackInvocationScan.EXHAUSTIVE,
    ) =
        CallbackInvocationFlow.fromCompiler(
            lease.identity,
            body,
            CallbackBindingEvidence.DeclaredInvoker(binding),
            emptyList(),
            obligations,
            scan,
        )

    private fun CallbackInvocationFlowFixture.observation(
        flow: CallbackInvocationFlow,
        callOffset: Int = 40,
        policy: CallbackNamedCallPolicy =
            CallbackNamedCallPolicy.Excluded(
                CallbackExclusionReason.NON_INLINE_ARGUMENT,
                occurrence(20, 180),
            ),
    ) =
        RelationCallbackObservation.fromNativeBoundary(
                request(),
                occurrence(callOffset, callOffset + 1),
                endpoint("sink", 610, 700, emptyList()).evidence,
                caller.evidence,
                RelationOccurrence.fromBoundary(
                        flow.body.file,
                        flow.body.range.startInclusive,
                        flow.body.range.endExclusive,
                    )
                    .value(),
                policy,
                CallbackInvocationFlowRead.Observed(flow),
                resultProjection =
                    io.github.amichne.kast.relation.contract.CallbackResultProjection.Unproven(
                        io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause.OUTSIDE_DOMAIN
                    ),
            )
            .value()

    private fun CallbackInvocationFlowFixture.request() =
        RelationRequest.start(
            caller,
            RelationMeaning.Callees,
            RelationBudget(
                ResourceBudget(
                    ResultLimit.parse(32).value(),
                    WorkUnitLimit.parse(100).value(),
                    ElapsedTimeLimitMillis.parse(1000).value(),
                ),
                RelationByteLimit.parse(100_000).value(),
            ),
        )
}

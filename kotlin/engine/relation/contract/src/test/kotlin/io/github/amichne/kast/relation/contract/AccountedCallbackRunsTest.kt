package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.DetachedVirtualFileUrl
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * `nativeBoundary` runs its parameter in its own body, and again in a lambda that a library member runs later. The
 * second run has no name, so no absence of a row can make a caller list complete.
 */
class AccountedCallbackRunsTest {
    private val fixture = CallbackInvocationFlowFixture()
    private val sink = fixture.endpoint("sink", 610, 700, emptyList())
    private val unnamed =
        Refinement.Rejected(
            StaticCallbackGraphFailure.Unavailable(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)
        )

    @Test
    fun `a caller outside the destination does not account for a run without a name`(): Unit =
        with(fixture) {
            val both = observed(flow(binding, listOf(direct, nested), listOf(invoked(nested.owner, target, 255, 310))))
            val observation = both.admitted(CallbackResultSite.Invocation(direct))
            assertEquals(CallbackRow.None(CallbackRowAbsence.OutsideDestination), observation.callbackRow())
            assertEquals(unnamed, CompleteCallbackCallAccount.admit(observation))
            assertEquals(unnamed, AccountedCallbackRuns.admit(observation))
        }

    @Test
    fun `an invoker outside the workspace does not account for a run without a name`(): Unit =
        with(fixture) {
            val outer = anonymous(15, 100)
            val supplied =
                CallbackArgumentBinding.fromCompiler(
                        invocation,
                        outer,
                        binding.position,
                        binding.parameter,
                    )
                    .value()
            val owners = listOf(invoked(outer, caller, 10, 110), invoked(nested.owner, target, 255, 310))
            val observation = observed(flow(supplied, listOf(direct, nested), owners))
            assertEquals(CallbackRow.None(CallbackRowAbsence.InvokerOutsideWorkspace), observation.callbackRow())
            assertEquals(unnamed, AccountedCallbackRuns.admit(observation))
        }

    @Test
    fun `one run in place accounts for the caller, inside or outside the destination`(): Unit =
        with(fixture) {
            val observation =
                observed(flow(binding, listOf(direct), emptyList())).admitted(CallbackResultSite.Invocation(direct))
            val complete = CompleteCallbackCallAccount.admit(observation).value()
            assertEquals(AccountedCallbackRuns.EveryRun, complete.runs)
            assertEquals(CallbackCallAccount.OutsideDestination, complete.account)
        }

    private val direct: CallbackParameterInvocation =
        with(fixture) {
            CallbackParameterInvocation.fromCompiler(
                    occurrence(320, 330),
                    RelationCallableBody.Named.fromCompiler(target.evidence).value(),
                )
                .value()
        }

    private fun flow(
        supply: CallbackArgumentBinding,
        invocations: List<CallbackParameterInvocation>,
        owners: List<CallbackBodyBinding>,
    ): CallbackInvocationFlow =
        with(fixture) {
            CallbackInvocationFlow.fromCompiler(
                    lease.identity,
                    body,
                    CallbackBindingEvidence.Bound(supply),
                    invocations,
                    if (owners.isEmpty()) emptySet() else setOf(CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION),
                    CallbackInvocationScan.EXHAUSTIVE,
                )
                .value()
                .withOwnerBindings(owners)
                .value()
        }

    private fun rule(invoker: CompilerGroundedSymbolEvidence): DeclaredCallbackEffectRule =
        with(fixture) {
            DeclaredCallbackEffectRule(
                identity =
                    DeclaredCallbackEffectRuleIdentity(
                        set = DeclaredEffectSetId.parse("acme-steps").value(),
                        version = DeclaredEffectSetVersion.parse(1).value(),
                        digest = DeclaredEffectSetDigest.parse("c".repeat(64)).value(),
                        rule = DeclaredCallbackEffectRuleId.parse("steps.step").value(),
                    ),
                callable = target.evidence.compilerIdentity,
                position = binding.position,
                effect =
                    DeclaredCallbackEffect.InvokedBy(
                        invoker.signature as CanonicalCompilerSignature.Function,
                        invoker.name,
                    ),
            )
        }

    /** The lambda [body] reaches a library member that runs it later. */
    private fun invoked(
        body: RelationCallableBody,
        supplier: RelationEndpoint.Resolved,
        start: Int,
        end: Int,
    ): CallbackBodyBinding =
        with(fixture) {
            val invoker = libraryInvoker()
            val declared =
                CallbackBindingEvidence.DeclaredInvoker(
                    CallbackDeclaredInvoker.fromDeclaredEffect(
                            lease.identity,
                            occurrence(start, end),
                            RelationCallableBody.Named.fromCompiler(supplier.evidence).value(),
                            target.evidence,
                            invoker,
                            rule(invoker),
                        )
                        .value()
                )
            val anonymous = body as RelationCallableBody.Anonymous
            val execution =
                CallbackInvocationFlow.fromCompiler(
                        lease.identity,
                        anonymous,
                        declared,
                        emptyList(),
                        emptySet(),
                        CallbackInvocationScan.EXHAUSTIVE,
                    )
                    .value()
            CallbackBodyBinding.fromCompiler(
                    anonymous,
                    CallbackBodySupply.Invocation(occurrence(start, end)),
                    declared,
                    setOf(CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION),
                )
                .value()
                .withExecution(execution)
                .value()
        }

    private fun libraryInvoker(): CompilerGroundedSymbolEvidence =
        with(fixture) {
            CompilerGroundedSymbolEvidence.fromBoundary(
                    SymbolDiscoveryFileIdentity.External(
                        DetachedVirtualFileUrl.parse("jar:///steps.jar!/steps/Steps.class").value()
                    ),
                    10,
                    40,
                    "run",
                    "steps.Steps.run",
                    target.evidence.kind,
                    CanonicalCompilerSignature.function("steps.Steps.run", null, emptyList(), emptyList(), 0).value(),
                )
                .value()
        }

    private fun observed(flow: CallbackInvocationFlow): RelationCallbackObservation =
        with(fixture) {
            RelationCallbackObservation.fromNativeBoundary(
                    request(),
                    occurrence(40, 41),
                    sink.evidence,
                    caller.evidence,
                    occurrence(30, 60),
                    CallbackNamedCallPolicy.Excluded(CallbackExclusionReason.NON_INLINE_ARGUMENT, occurrence(20, 80)),
                    CallbackInvocationFlowRead.Observed(flow),
                    CallbackResultProjection.Unproven(CallbackInvocationFlowCause.OUTSIDE_DOMAIN),
                )
                .value()
        }

    private fun RelationCallbackObservation.admitted(site: CallbackResultSite): RelationCallbackObservation =
        with(fixture) {
            val membership = CallbackResultMembership.fromNativeScope(request(), site).value()
            projectResult(request(), CallbackResultProjection.Admitted(membership)).value()
        }

    private fun request(): RelationRequest =
        with(fixture) {
            RelationRequest.start(
                sink,
                RelationMeaning.Callers,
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
}

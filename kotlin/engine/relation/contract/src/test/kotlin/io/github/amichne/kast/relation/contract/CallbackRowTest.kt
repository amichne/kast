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

/** Each binding variant decides its own CALLERS row; no default branch can name a callback edge. */
class CallbackRowTest {
    private val fixture = CallbackInvocationFlowFixture()
    private val sink = fixture.endpoint("sink", 610, 700, emptyList())
    private val rule =
        DeclaredCallbackEffectRuleIdentity(
            set = DeclaredEffectSetId.parse("acme-steps").value(),
            version = DeclaredEffectSetVersion.parse(1).value(),
            digest = DeclaredEffectSetDigest.parse("c".repeat(64)).value(),
            rule = DeclaredCallbackEffectRuleId.parse("steps.step").value(),
        )

    @Test
    fun `a call the named policy admits is already a named fact`() {
        val flow = CallbackInvocationFlowRead.Unavailable(CallbackInvocationFlowCause.STORED_CALLBACK)
        for (policy in listOf(CallbackNamedCallPolicy.AdmittedDirect, CallbackNamedCallPolicy.AdmittedInline)) {
            assertEquals(CallbackRow.AlreadyNamed, observation(flow, policy).callbackRow())
        }
    }

    @Test
    fun `an unavailable flow, an obligation or an incomplete scan names no caller`() {
        val stored = CallbackInvocationFlowRead.Unavailable(CallbackInvocationFlowCause.STORED_CALLBACK)
        assertEquals(none(CallbackRowAbsence.Flow(CallbackInvocationFlowCause.STORED_CALLBACK)), row(stored))
        val obligated =
            fixture.observed(
                emptyList(),
                setOf(
                    CallbackInvocationFlowCause.NO_INVOCATION_PROVEN,
                    CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE,
                ),
            )
        assertEquals(
            none(CallbackRowAbsence.Flow(CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE)),
            row(CallbackInvocationFlowRead.Observed(obligated)),
        )
        val direct =
            CallbackParameterInvocation.fromCompiler(
                    fixture.occurrence(270, 285),
                    RelationCallableBody.Named.fromCompiler(fixture.target.evidence).value(),
                )
                .value()
        val incomplete = fixture.create(fixture.binding, listOf(direct)).value()
        assertEquals(none(CallbackRowAbsence.ScanUnproven), row(CallbackInvocationFlowRead.Observed(incomplete)))
    }

    @Test
    fun `a dependency contract names the lexical owner with the authority that states it`() {
        val binary = dependencyFlow()
        assertEquals(
            named(
                fixture.caller.evidence,
                RelationCallerAttribution.CallbackInPlace(
                    CallbackInPlaceProof.BinaryContract,
                    CallbackEvidenceClass.ASSERTED_CONTRACT,
                ),
            ),
            row(CallbackInvocationFlowRead.Observed(binary)),
        )
    }

    @Test
    fun `a declared invoker names the workspace member and rejects a library member`() {
        val workspace = fixture.endpoint("run", 420, 500, emptyList()).evidence
        val destination = CallbackResultSite.Occurrence(fixture.occurrence(420, 500))
        val flow = CallbackInvocationFlowRead.Observed(invokerFlow(workspace))
        assertEquals(
            named(workspace, RelationCallerAttribution.CallbackInvoker(rule)),
            observation(flow, excluded(), destination).callbackRow(),
        )
        assertEquals(
            none(CallbackRowAbsence.InvokerOutsideWorkspace),
            observation(CallbackInvocationFlowRead.Observed(invokerFlow(fixture.libraryInvoker())), excluded(), null)
                .callbackRow(),
        )
    }

    @Test
    fun `a registration site cannot admit a declared invoker as a caller`() {
        val invoker = fixture.endpoint("run", 420, 500, emptyList()).evidence
        val flow = CallbackInvocationFlowRead.Observed(invokerFlow(invoker))
        val raw = observation(flow, excluded(), destination = null)
        assertEquals(
            none(CallbackRowAbsence.DestinationUnproven(CallbackInvocationFlowCause.OUTSIDE_DOMAIN)),
            raw.callbackRow(),
        )
        val read = request(sink, RelationMeaning.Callers)
        val registration = CallbackResultSite.Occurrence(raw.occurrence)
        val membership = CallbackResultMembership.fromNativeScope(read, registration).value()
        assertEquals(
            Refinement.Rejected(RelationCallbackObservationFailure.RESULT_PROJECTION_MISMATCH),
            raw.projectResult(read, CallbackResultProjection.Admitted(membership)),
        )
    }

    @Test
    fun `an in-place edge names no caller unless the occurrence is inside the destination`() {
        val flow = CallbackInvocationFlowRead.Observed(dependencyFlow())
        val outside =
            observation(flow, excluded(), destination = null)
                .projectResult(
                    request(sink, RelationMeaning.Callers),
                    CallbackResultProjection.Unproven(CallbackInvocationFlowCause.OUTSIDE_DOMAIN),
                )
                .value()
        assertEquals(
            none(CallbackRowAbsence.DestinationUnproven(CallbackInvocationFlowCause.OUTSIDE_DOMAIN)),
            outside.callbackRow(),
        )
        val invocation =
            CallbackParameterInvocation.fromCompiler(
                    fixture.occurrence(270, 285),
                    RelationCallableBody.Named.fromCompiler(fixture.target.evidence).value(),
                )
                .value()
        val scanned =
            CallbackInvocationFlowRead.Observed(
                CallbackInvocationFlow.fromCompiler(
                        fixture.lease.identity,
                        fixture.body,
                        CallbackBindingEvidence.Bound(fixture.binding),
                        listOf(invocation),
                        emptySet(),
                        CallbackInvocationScan.EXHAUSTIVE,
                    )
                    .value()
            )
        assertEquals(
            named(
                fixture.caller.evidence,
                RelationCallerAttribution.CallbackInPlace(
                    CallbackInPlaceProof.CompilerScan,
                    CallbackEvidenceClass.SCANNED_BODY,
                ),
            ),
            row(scanned),
        )
        // Only the invocation is inside the destination: the lexical owner, which the row names, is not.
        assertEquals(
            none(CallbackRowAbsence.OutsideDestination),
            observation(scanned, excluded(), CallbackResultSite.Invocation(invocation)).callbackRow(),
        )
    }

    @Test
    fun `a callee row and a caller row name one in-place edge`() {
        val flow = CallbackInvocationFlowRead.Observed(dependencyFlow())
        assertEquals(row(flow), callee(flow, CallbackResultSite.Target(sink.evidence)).callbackRow())
        assertEquals(
            none(CallbackRowAbsence.DestinationUnproven(CallbackInvocationFlowCause.OUTSIDE_DOMAIN)),
            callee(flow, destination = null).callbackRow(),
        )
    }

    @Test
    fun `a member that later runs the callback is a caller, and the call is not a callee of its supplier`() {
        val workspace = fixture.endpoint("run", 420, 500, emptyList()).evidence
        val flow = CallbackInvocationFlowRead.Observed(invokerFlow(workspace))
        assertEquals(
            none(CallbackRowAbsence.LaterRunner),
            callee(flow, CallbackResultSite.Target(sink.evidence)).callbackRow(),
        )
    }

    private fun callee(flow: CallbackInvocationFlowRead, destination: CallbackResultSite?) =
        observation(flow, excluded(), destination, request(fixture.caller, RelationMeaning.Callees))

    private fun row(flow: CallbackInvocationFlowRead): CallbackRow = observation(flow, excluded()).callbackRow()

    private fun none(reason: CallbackRowAbsence) = CallbackRow.None(reason)

    private fun named(source: CompilerGroundedSymbolEvidence, attribution: RelationCallerAttribution) =
        CallbackRow.Named(source, sink.evidence, attribution)

    private fun excluded() =
        CallbackNamedCallPolicy.Excluded(CallbackExclusionReason.NON_INLINE_ARGUMENT, fixture.occurrence(20, 180))

    /** By default native membership admits the occurrence, so the lexical owner is inside the destination. */
    private fun observation(
        flow: CallbackInvocationFlowRead,
        policy: CallbackNamedCallPolicy,
        destination: CallbackResultSite? = CallbackResultSite.Occurrence(fixture.occurrence(40, 41)),
        read: RelationRequest = request(sink, RelationMeaning.Callers),
    ): RelationCallbackObservation {
        val observation =
            RelationCallbackObservation.fromNativeBoundary(
                    read,
                    fixture.occurrence(40, 41),
                    sink.evidence,
                    fixture.caller.evidence,
                    fixture.occurrence(30, 60),
                    policy,
                    flow,
                    CallbackResultProjection.Unproven(CallbackInvocationFlowCause.OUTSIDE_DOMAIN),
                )
                .value()
        if (destination == null) return observation
        val membership = CallbackResultMembership.fromNativeScope(read, destination).value()
        return observation.projectResult(read, CallbackResultProjection.Admitted(membership)).value()
    }

    private fun dependencyFlow(): CallbackInvocationFlow =
        with(fixture) {
            val external =
                CompilerGroundedSymbolEvidence.fromBoundary(
                        SymbolDiscoveryFileIdentity.External(
                            DetachedVirtualFileUrl.parse("jar:///stdlib.jar!/kotlin/StandardKt.class").value()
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
            CallbackInvocationFlow.fromCompiler(
                    lease.identity,
                    body,
                    CallbackBindingEvidence.DependencyContract(binding),
                    emptyList(),
                    emptySet(),
                    CallbackInvocationScan.EXHAUSTIVE,
                )
                .value()
        }

    private fun invokerFlow(invoker: CompilerGroundedSymbolEvidence): CallbackInvocationFlow =
        with(fixture) {
            val declared =
                DeclaredCallbackEffectRule(
                    identity = rule,
                    callable = target.evidence.compilerIdentity,
                    position = ValueArgumentPosition.parse(1).value(),
                    effect =
                        DeclaredCallbackEffect.InvokedBy(
                            invoker.signature as CanonicalCompilerSignature.Function,
                            invoker.name,
                        ),
                )
            val binding =
                CallbackDeclaredInvoker.fromDeclaredEffect(
                        lease.identity,
                        occurrence(20, 80),
                        supplyingOwner,
                        target.evidence,
                        invoker,
                        declared,
                    )
                    .value()
            CallbackInvocationFlow.fromCompiler(
                    lease.identity,
                    body,
                    CallbackBindingEvidence.DeclaredInvoker(binding),
                    emptyList(),
                    emptySet(),
                    CallbackInvocationScan.EXHAUSTIVE,
                )
                .value()
        }

    private fun CallbackInvocationFlowFixture.libraryInvoker() =
        CompilerGroundedSymbolEvidence.fromBoundary(
                SymbolDiscoveryFileIdentity.External(
                    DetachedVirtualFileUrl.parse("jar:///steps.jar!/steps/Steps.class").value()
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

    private fun request(subject: RelationEndpoint, meaning: RelationMeaning) =
        RelationRequest.start(
            subject,
            meaning,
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

private fun <V, F> io.github.amichne.kast.kernel.Refinement<V, F>.value(): V =
    when (this) {
        is io.github.amichne.kast.kernel.Refinement.Refined -> value
        is io.github.amichne.kast.kernel.Refinement.Rejected -> error(failure.toString())
    }

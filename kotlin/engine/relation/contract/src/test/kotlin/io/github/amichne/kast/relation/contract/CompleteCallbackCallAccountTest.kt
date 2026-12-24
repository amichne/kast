package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.kernel.ResourceBudget
import io.github.amichne.kast.kernel.ResultLimit
import io.github.amichne.kast.kernel.WorkUnitLimit
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Test

/**
 * `fun read() { val block = { sink() }; block() }` keeps the lambda in an immutable value. Explicit compiler facts
 * state the uses of that value; these cases do not establish native resolution.
 */
class CompleteCallbackCallAccountTest {
    private val fixture = CallbackInvocationFlowFixture()
    private val sink = fixture.endpoint("sink", 610, 700, emptyList())

    @Test
    fun `a value that runs with no caller row has no account, although its graph is complete`() {
        val observation = observation(Use.INVOKED)
        assertInstanceOf(Refinement.Refined::class.java, CompleteStaticCallbackGraph.admit(observation))
        assertEquals(CallbackCallerRow.None(CallbackCallerRowAbsence.ImmutableValue), observation.callerRow())
        assertEquals(
            Refinement.Rejected(
                StaticCallbackGraphFailure.Unavailable(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)
            ),
            CompleteCallbackCallAccount.admit(observation),
        )
    }

    @Test
    fun `a value that nothing runs has an account without a caller row`() {
        val account = with(fixture) { CompleteCallbackCallAccount.admit(observation(Use.UNUSED)).value() }
        assertEquals(CallbackCallerRow.None(CallbackCallerRowAbsence.ImmutableValue), account.row)
        assertEquals(
            emptyList<StaticCallbackEdge>(),
            account.graph.edges.filterIsInstance<StaticCallbackEdge.ImmutableUses>(),
        )
    }

    @Test
    fun `a callee list has no account of a value that runs either`() {
        val observation = observation(Use.INVOKED, RelationMeaning.Callees)
        assertEquals(CallbackCallerRow.None(CallbackCallerRowAbsence.NotCallers), observation.callerRow())
        assertEquals(
            Refinement.Rejected(
                StaticCallbackGraphFailure.Unavailable(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)
            ),
            CompleteCallbackCallAccount.admit(observation),
        )
    }

    @Test
    fun `a callee list accounts for a value that nothing runs`() {
        val account =
            with(fixture) {
                CompleteCallbackCallAccount.admit(observation(Use.UNUSED, RelationMeaning.Callees)).value()
            }
        assertEquals(CallbackCallerRow.None(CallbackCallerRowAbsence.NotCallers), account.row)
    }

    @Test
    fun `a callee list has no account of a lambda argument that another function runs`() {
        val observation = argument(listOf(invocation()))
        assertInstanceOf(Refinement.Refined::class.java, CompleteStaticCallbackGraph.admit(observation))
        assertEquals(
            Refinement.Rejected(
                StaticCallbackGraphFailure.Unavailable(CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY)
            ),
            CompleteCallbackCallAccount.admit(observation),
        )
    }

    @Test
    fun `a callee list accounts for a lambda argument that an exhaustive scan shows nothing runs`() {
        val account = with(fixture) { CompleteCallbackCallAccount.admit(argument(emptyList())).value() }
        assertEquals(CallbackCallerRow.None(CallbackCallerRowAbsence.NotCallers), account.row)
    }

    /** `nativeBoundary(project) { sink() }` in `read` passes the lambda to a function that can invoke it. */
    private fun argument(invocations: List<CallbackParameterInvocation>): RelationCallbackObservation =
        with(fixture) {
            val flow =
                CallbackInvocationFlow.fromCompiler(
                        lease.identity,
                        body,
                        CallbackBindingEvidence.Bound(binding),
                        invocations,
                        emptySet(),
                        CallbackInvocationScan.EXHAUSTIVE,
                    )
                    .value()
            RelationCallbackObservation.fromNativeBoundary(
                    request(RelationMeaning.Callees),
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

    private fun invocation(): CallbackParameterInvocation =
        with(fixture) {
            CallbackParameterInvocation.fromCompiler(
                    occurrence(320, 330),
                    RelationCallableBody.Named.fromCompiler(target.evidence).value(),
                )
                .value()
        }

    private enum class Use {
        INVOKED,
        UNUSED,
    }

    private fun observation(use: Use, meaning: RelationMeaning = RelationMeaning.Callers): RelationCallbackObservation =
        with(fixture) {
            val source = ValueSite.fromCompiler(caller, body.range, ValueRole.ExpressionResult).value()
            val origin = ImmutableCallbackValueOrigin.Anonymous(body)
            val flow =
                ImmutableCallbackInvocationFlow.fromCompiler(
                        origin,
                        source,
                        listOf(
                            when (use) {
                                Use.INVOKED -> invoked(origin, source)
                                Use.UNUSED ->
                                    ImmutableCallbackInvocationUse.Unused(
                                        ImmutableCallbackValue.fromCompiler(origin, source, source, emptyList()).value()
                                    )
                            }
                        ),
                        emptySet(),
                        CallbackInvocationScan.EXHAUSTIVE,
                    )
                    .value()
            RelationCallbackObservation.fromNativeBoundary(
                    request(meaning),
                    occurrence(40, 41),
                    sink.evidence,
                    caller.evidence,
                    occurrence(30, 60),
                    CallbackNamedCallPolicy.Excluded(CallbackExclusionReason.STORED_CALLBACK, occurrence(20, 80)),
                    CallbackInvocationFlowRead.Immutable(flow),
                    CallbackResultProjection.Unproven(CallbackInvocationFlowCause.OUTSIDE_DOMAIN),
                )
                .value()
        }

    /** `block()` in `read`, after `val block = { ... }`. */
    private fun CallbackInvocationFlowFixture.invoked(
        origin: ImmutableCallbackValueOrigin.Anonymous,
        source: ValueSite,
    ): ImmutableCallbackInvocationUse.Direct {
        val local = ValueSite.fromCompiler(caller, range(25, 28), ValueRole.LocalBinding).value()
        val destination = ValueSite.fromCompiler(caller, range(62, 64), ValueRole.LocalRead).value()
        val value =
            ImmutableCallbackValue.fromCompiler(
                    origin,
                    source,
                    destination,
                    listOf(
                        ValueTransfer.fromCompiler(source, local, ValueTransferKind.LOCAL_BINDING).value(),
                        ValueTransfer.fromCompiler(local, destination, ValueTransferKind.LOCAL_READ).value(),
                    ),
                )
                .value()
        val binding =
            CallbackDirectInvocationBinding.fromCompiler(lease.identity, occurrence(61, 66), supplyingOwner).value()
        return ImmutableCallbackInvocationUse.Direct(value, binding)
    }

    private fun request(meaning: RelationMeaning) =
        with(fixture) {
            RelationRequest.start(
                when (meaning) {
                    RelationMeaning.Callers -> sink
                    else -> caller
                },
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
}

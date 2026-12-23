package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationLimitation
import io.github.amichne.kast.relation.contract.RelationSearchBoundary
import io.github.amichne.kast.relation.contract.ValueFlowObligationEvidence
import io.github.amichne.kast.relation.contract.ValueFlowRead
import io.github.amichne.kast.relation.contract.ValueFlowRequest
import io.github.amichne.kast.relation.contract.ValueFlowStep
import io.github.amichne.kast.relation.contract.ValueImplementationCoverage
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueSite
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import kotlinx.coroutines.runBlocking

/** A configured read limit applies to the searches inside value flow, as it does to a relation read. */
class NativeValueFlowReadLimitsTest : NativePacketValueFixtureTest() {
    override val fixtureSdkName = "value-flow-read-limits-jdk"

    fun testAConfiguredCandidateLimitLeavesTheImplementationInventoryIncomplete() {
        val fixture = packetFixture(listOf(MAIN))
        val selected = fixture.markedExpression(PacketDeclaration(MAIN, "", "dispatchReceiver"), "receiver")
        val read =
            ValueSite.fromCompiler(RelationEndpoint.subject(selected.enclosing), selected.anchor, ValueRole.LocalRead)
                .nativeRefined()
        val receiver = step(fixture, read, ReadLimits.Default).transfers.single().target
        assertEquals(2, step(fixture, receiver, ReadLimits.Default).transfers.size)

        val limits = ReadLimits.resolve(mapOf("KAST_READ_RELATION_CANDIDATES" to "1")).nativeRefined()
        val limited = step(fixture, receiver, limits)
        val incomplete =
            limited.obligations
                .mapNotNull { (it.evidence as? ValueFlowObligationEvidence.ImplementationDispatch)?.dispatch?.coverage }
                .filterIsInstance<ValueImplementationCoverage.Incomplete>()
        assertTrue(
            "The configured candidate limit must reach the implementation search: ${limited.obligations}",
            incomplete.any { RelationLimitation.CANDIDATE_LIMIT_REACHED in it.evidence.limitations },
        )
    }

    private fun step(fixture: NativePacketValueFixture, source: ValueSite, limits: ReadLimits): ValueFlowStep {
        val read = runBlocking {
            IntellijValueFlowCompilerAdapter(IntellijReadObservation.None, limits)
                .read(
                    project = project,
                    current = fixture.lease,
                    request = ValueFlowRequest(source, fixture.budget, RelationSearchBoundary.RETAINED_SUBJECT),
                    model = fixture.model,
                )
        }
        assertTrue("The value flow read must be observed: $read", read is ValueFlowRead.Observed)
        return (read as ValueFlowRead.Observed).step
    }

    private companion object {
        const val MAIN = "src/main/kotlin/fixture/controls/ReceiverDispatchControls.kt"
    }
}

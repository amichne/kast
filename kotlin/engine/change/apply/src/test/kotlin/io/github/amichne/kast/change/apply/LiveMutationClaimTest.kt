package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveAddDeclarationChangePlan
import io.github.amichne.kast.change.contract.LiveAddDeclarationPlanCodec
import io.github.amichne.kast.change.contract.LiveChangeApplicationClaim
import io.github.amichne.kast.change.contract.LiveChangeApplicationStore
import io.github.amichne.kast.change.recovery.AddDeclarationRecoveryService
import io.github.amichne.kast.change.recovery.PrepareAddDeclarationRecoveryResult
import io.github.amichne.kast.change.recovery.RecoveryPreparationPort
import io.github.amichne.kast.evidence.contract.MutationRecoveryEvidenceStore
import io.github.amichne.kast.evidence.contract.MutationRecoveryPersistResult
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.MovingLiveReadAuthorityFixture
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class LiveMutationClaimTest {
    private val plan =
        assertInstanceOf<Refinement.Refined<LiveAddDeclarationChangePlan>>(
                LiveAddDeclarationPlanCodec.decode(
                    checkNotNull(javaClass.getResource("/live-add-declaration-plan-v2.json")).readText()
                )
            )
            .value
    private val requested = checkNotNull(ChangePlanIdentity.parse("plan:${plan.planId.value}"))
    private val events = mutableListOf<String>()

    @Test
    fun `a different permanent claim leaves the attempt interrupted before recovery`() {
        val foreign = checkNotNull(ChangePlanIdentity.parse("plan:${"b".repeat(64)}"))
        val result = prepare(current(), LiveChangeApplicationClaim.Claimed(foreign))
        assertEquals(LiveMutationPreparation.ClaimedWithoutRecovery, result)
        assertEquals(listOf("claim"), events)
    }

    @Test
    fun `a matching permanent claim precedes the durable preparation for this exact plan`() {
        val result = prepare(current(), LiveChangeApplicationClaim.Claimed(requested))
        val authority = assertInstanceOf<LiveMutationPreparation.Ready>(result).authority
        assertEquals(plan.planId, authority.plan.planId)
        assertEquals(plan.planId.value, authority.recovery.record.binding.value)
        assertEquals(listOf("claim", "prepare"), events)
    }

    @Test
    fun `a separate preparation for identical bytes cannot be replayed into this claim`() {
        val claim = LiveChangeApplicationClaim.Claimed(requested)
        val previous = assertInstanceOf<LiveMutationPreparation.Ready>(prepare(current(), claim))
        events.clear()

        val replay =
            prepare(current(), claim) {
                RecoveryPreparationPort { PrepareAddDeclarationRecoveryResult.Prepared(previous.authority.recovery) }
            }

        assertEquals(LiveMutationPreparation.ClaimedWithoutRecovery, replay)
        assertEquals(listOf("claim"), events)
    }

    @Test
    fun `an already attempted plan never prepares again`() {
        assertEquals(
            LiveMutationPreparation.AlreadyAttempted,
            prepare(current(), LiveChangeApplicationClaim.AlreadyAttempted),
        )
        assertEquals(listOf("claim"), events)
    }

    @Test
    fun `a changed epoch cannot even claim the attempt`() {
        val result = prepare(current(advanceAfterPlan = true), LiveChangeApplicationClaim.Claimed(requested))
        assertEquals(LiveMutationPreparation.Rejected(LiveMutationAdmissionFailure.BASIS_MOVED), result)
        assertEquals(emptyList<String>(), events)
    }

    private fun prepare(
        candidate: LiveMutationCandidate,
        response: LiveChangeApplicationClaim,
        preparation: (AddDeclarationRecoveryService) -> RecoveryPreparationPort = { it },
    ): LiveMutationPreparation {
        val attempts =
            object : LiveChangeApplicationStore {
                override fun claimApplication(identity: ChangePlanIdentity): LiveChangeApplicationClaim {
                    assertEquals(requested, identity)
                    events.add("claim")
                    return response
                }

                override fun applicationHistory(identity: ChangePlanIdentity): Nothing =
                    error("Use the permanent claim")
            }
        val delegate = InMemoryApplyRecoveryStore()
        val store =
            object : MutationRecoveryEvidenceStore by delegate {
                override fun prepare(
                    record: MutationRecoveryRecord.PreWriteDurable
                ): MutationRecoveryPersistResult<MutationRecoveryRecord.PreWriteDurable> {
                    events.add("prepare")
                    return delegate.prepare(record)
                }
            }
        return LiveMutationAuthority.prepare(candidate, attempts, preparation(AddDeclarationRecoveryService(store)))
    }

    private fun current(advanceAfterPlan: Boolean = false): LiveMutationCandidate {
        val basis = plan.basis.observation
        val source = MovingLiveReadAuthorityFixture(basis.reference.workspaceRoot, UUID(0L, 1L))
        var current = source.admit()
        // The checked-in v2 plan was made at epoch 7. Obtain it through the original owner.
        repeat(6) { current = source.advance() }
        assertEquals(basis.reference, current.reference)
        val observed =
            ObservedMutationSource.capture(
                plan.target.file,
                "package sample\nfun service() = 1\n".toByteArray(),
                SourceWriteAccess.Writable,
            )
        return LiveMutationCandidate(
            plan = plan,
            current = if (advanceAfterPlan) source.advance() else current,
            model = basis.model,
            observed = assertInstanceOf<Refinement.Refined<ObservedMutationSource>>(observed).value,
        )
    }
}

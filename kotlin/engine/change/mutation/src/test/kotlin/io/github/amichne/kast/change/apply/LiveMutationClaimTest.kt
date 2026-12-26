package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.ChangePlanIdentity
import io.github.amichne.kast.change.contract.LiveAddDeclarationChangePlan
import io.github.amichne.kast.change.contract.LiveAddDeclarationPlanCodec
import io.github.amichne.kast.change.contract.LiveChangeApplicationClaim
import io.github.amichne.kast.change.contract.LiveChangePlanStoreFailure
import io.github.amichne.kast.change.recovery.AppliedAddDeclarationRecovery
import io.github.amichne.kast.change.recovery.PrepareAddDeclarationRecoveryResult
import io.github.amichne.kast.change.recovery.PreparedAddDeclarationRecovery
import io.github.amichne.kast.change.recovery.RecordAppliedAddDeclarationResult
import io.github.amichne.kast.change.recovery.RecoveryPreparationPort
import io.github.amichne.kast.change.verify.LiveReceiptFailure
import io.github.amichne.kast.change.verify.validateRecoveryBinding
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
        assertEquals(LiveMutationPreparation.AttemptInterrupted, result)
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
        val previous = assertInstanceOf<LiveMutationPreparation.Ready>(prepare(current(owner = owner()), claim))
        events.clear()

        val replay =
            prepare(current(), claim) {
                RecoveryPreparationPort { PrepareAddDeclarationRecoveryResult.Prepared(previous.authority.recovery) }
            }

        assertEquals(LiveMutationPreparation.AttemptInterrupted, replay)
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

    @Test
    fun `a candidate retained after its observation moves cannot claim`() {
        val candidate = current()
        val _ = source.advance()
        assertMoved(candidate)
    }

    @Test
    fun `a candidate retained after its owner retires cannot claim`() {
        val candidate = current()
        source.retire()
        assertMoved(candidate)
    }

    private fun assertMoved(candidate: LiveMutationCandidate) {
        val result = prepare(candidate, LiveChangeApplicationClaim.Claimed(requested))
        assertEquals(LiveMutationPreparation.Rejected(LiveMutationAdmissionFailure.BASIS_MOVED), result)
        assertEquals(emptyList<String>(), events)
    }

    @Test
    fun `a claim racing retirement stays interrupted before recovery`() {
        val result = prepare(current(), LiveChangeApplicationClaim.Claimed(requested), onClaim = { source.retire() })
        assertEquals(LiveMutationPreparation.AttemptInterrupted, result)
        assertEquals(listOf("claim", "withhold"), events)
    }

    @Test
    fun `retirement while persisting the preparation never delivers a live authority`() {
        val result =
            prepare(current(), LiveChangeApplicationClaim.Claimed(requested)) { delegate ->
                RecoveryPreparationPort { input -> delegate.prepare(input).also { source.retire() } }
            }
        assertEquals(LiveMutationPreparation.AttemptInterrupted, result)
        assertEquals(listOf("claim", "prepare", "withhold"), events)
    }

    @Test
    fun `a different preparation with the identical record digest cannot discharge a live receipt`() {
        val claim = LiveChangeApplicationClaim.Claimed(requested)
        val candidate = current()
        val one = assertInstanceOf<LiveMutationPreparation.Ready>(prepare(candidate, claim)).authority
        val secondStore = InMemoryApplyRecoveryStore()
        val other =
            assertInstanceOf<LiveMutationPreparation.Ready>(prepare(candidate, claim, delegate = secondStore)).authority
        assertEquals(one.recovery.record.digest, other.recovery.record.digest)
        val stored =
            assertInstanceOf<RecordAppliedAddDeclarationResult.Recorded>(
                    AppliedAddDeclarationRecovery.persist(other.recovery, secondStore)
                )
                .recovery
        assertEquals(Refinement.Refined(Unit), validateRecoveryBinding(other, stored))
        assertEquals(Refinement.Rejected(LiveReceiptFailure.RECOVERY_MISMATCH), validateRecoveryBinding(one, stored))
    }

    private fun prepare(
        candidate: LiveMutationCandidate,
        response: LiveChangeApplicationClaim,
        delegate: InMemoryApplyRecoveryStore = InMemoryApplyRecoveryStore(),
        onClaim: () -> Unit = {},
        preparation: (RecoveryPreparationPort) -> RecoveryPreparationPort = { it },
    ): LiveMutationPreparation {
        val attempts =
            object : LiveMutationAttemptStore {
                override fun claimApplication(identity: ChangePlanIdentity): LiveChangeApplicationClaim {
                    assertEquals(requested, identity)
                    events.add("claim")
                    onClaim()
                    return response
                }

                override fun recordWithheld(proof: WithheldMutation): Refinement.Rejected<LiveChangePlanStoreFailure> {
                    assertEquals(requested, proof.identity)
                    events.add("withhold")
                    return Refinement.Rejected(LiveChangePlanStoreFailure.STORAGE_UNAVAILABLE)
                }

                override fun applicationHistory(identity: ChangePlanIdentity): Nothing =
                    error("Use the permanent claim")
            }
        val store =
            object : MutationRecoveryEvidenceStore by delegate {
                override fun prepare(
                    record: MutationRecoveryRecord.PreWriteDurable
                ): MutationRecoveryPersistResult<MutationRecoveryRecord.PreWriteDurable> {
                    events.add("prepare")
                    return delegate.prepare(record)
                }
            }
        return LiveMutationAuthority.prepare(
            candidate,
            attempts,
            preparation(RecoveryPreparationPort { input -> PreparedAddDeclarationRecovery.persist(input, store) }),
        )
    }

    private fun owner() = MovingLiveReadAuthorityFixture(plan.basis.observation.reference.workspaceRoot, UUID(0L, 1L))

    private val source = owner()

    private fun current(
        advanceAfterPlan: Boolean = false,
        owner: MovingLiveReadAuthorityFixture = source,
    ): LiveMutationCandidate {
        val basis = plan.basis.observation
        var current = owner.admit()
        // The checked-in v2 plan was made at epoch 7. Obtain it through the original owner.
        repeat(6) { current = owner.advance() }
        assertEquals(basis.reference, current.reference)
        val observed =
            ObservedMutationSource.capture(
                plan.target.file,
                "package sample\nfun service() = 1\n".toByteArray(),
                SourceWriteAccess.Writable,
            )
        return LiveMutationCandidate(
            plan = plan,
            current = if (advanceAfterPlan) owner.advance() else current,
            model = basis.model,
            observed = assertInstanceOf<Refinement.Refined<ObservedMutationSource>>(observed).value,
        )
    }
}

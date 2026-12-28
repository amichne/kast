package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.HostedEndpointFailure
import io.github.amichne.kast.protocol.contract.IdeHostBuildIdentity
import io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity
import io.github.amichne.kast.protocol.contract.IdeHostStopRequirement
import io.github.amichne.kast.protocol.contract.IdeLifecycleCommand
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class HostedApplicationSettlementTest {
    private val identity =
        IdeHostRuntimeIdentity(
            "/idea",
            "/profile",
            42,
            100,
            "host",
            IdeHostBuildIdentity("1.2.3", "a".repeat(40), "b".repeat(40)),
        )

    private val seed = IdeLifecycleCommand.StopHost("host", "seed", IdeHostStopRequirement.IDLE)

    @Test
    fun `a seed stop never fences an admitted query or steals another settlement`() {
        val admission = HostedApplicationAdmission()
        val owner = HostedApplicationSettlement(admission, identity, { HostNativeSettlement.Settled }, { false })
        val query = admission.enter() as HostedApplicationAdmission.Admission.Admitted
        val busy = IdeLifecycleResult.Blocked(IdeLifecycleFailure.PROJECT_BUSY)
        query.lease.use {
            assertEquals(busy, owner.stopIfIdle(seed, { false }, LifecycleReply.Companion::immediate).result)
        }
        assertTrue(admission.idleFor(0))
        assertEquals(HostedApplicationAdmission.Settlement.Idle, admission.settle("upgrade"))
        assertEquals(busy, owner.stopIfIdle(seed, { false }, LifecycleReply.Companion::immediate).result)
        assertTrue(admission.settledFor("upgrade"))
    }

    @Test
    fun `preexisting native work or an unresolved mutation leaves admission open`() {
        val admission = HostedApplicationAdmission()
        var work = HostNativeSettlement.Busy
        var preparing = false
        val owner = HostedApplicationSettlement(admission, identity, { work }, { preparing })
        fun attempt(indexing: Boolean = false) =
            owner.stopIfIdle(seed, { indexing }, LifecycleReply.Companion::immediate).result
        val busy = IdeLifecycleResult.Blocked(IdeLifecycleFailure.PROJECT_BUSY)
        assertEquals(busy, attempt())
        work = HostNativeSettlement.UnresolvedMutation
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED), attempt())
        work = HostNativeSettlement.Settled
        assertEquals(busy, attempt(indexing = true))
        preparing = true
        assertEquals(busy, attempt())
        assertTrue(admission.idleFor(0))
        assertFalse(owner.canUnload())
    }

    @Test
    fun `an upgrade may fence admission while the seed request checks native work`() {
        val admission = HostedApplicationAdmission()
        var first = true
        val owner =
            HostedApplicationSettlement(
                admission,
                identity,
                {
                    if (first) {
                        first = false
                        assertEquals(HostedApplicationAdmission.Settlement.Idle, admission.settle("upgrade"))
                    }
                    HostNativeSettlement.Settled
                },
                { false },
            )
        val reply = owner.stopIfIdle(seed, { false }, LifecycleReply.Companion::immediate)
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.PROJECT_BUSY), reply.result)
        assertTrue(admission.settledFor("upgrade"))
        assertFalse(owner.canUnload())
    }

    @Test
    fun `a mutation observed inside the idle fence vetoes exit and leaves recovery admitted`() {
        val admission = HostedApplicationAdmission()
        val owner =
            HostedApplicationSettlement(
                admission = admission,
                identity = identity,
                inspect = {
                    if (admission.fencedAndIdle()) HostNativeSettlement.UnresolvedMutation
                    else HostNativeSettlement.Settled
                },
                hasPreparation = { false },
            )
        val reply = owner.stopIfIdle(seed, { false }, LifecycleReply.Companion::immediate)
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED), reply.result)
        assertFalse(owner.canUnload())
        assertInstanceOf(HostedApplicationAdmission.Admission.Admitted::class.java, admission.enter())
    }

    /** A Host that keeps running must accept the restore that ends the edit, and each other request. */
    @Test
    fun `a settlement that an unfinished edit prevents leaves requests admitted`() {
        val admission = HostedApplicationAdmission()
        val owner =
            HostedApplicationSettlement(
                admission = admission,
                identity = identity,
                inspect = { HostNativeSettlement.UnresolvedMutation },
                hasPreparation = { false },
            )
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED),
            owner.settle(IdeLifecycleCommand.SettleHost("host", "update")),
        )
        assertFalse(owner.canUnload())
        assertInstanceOf(HostedApplicationAdmission.Admission.Admitted::class.java, admission.enter())
    }

    @Test
    fun `a failed write reopens admission even with new mutation evidence`() = runBlocking {
        val admission = HostedApplicationAdmission()
        var work: HostNativeSettlement = HostNativeSettlement.Settled
        val owner = HostedApplicationSettlement(admission, identity, { work }, { false })
        val reply = owner.stopIfIdle(seed, { false }, LifecycleReply.Companion::immediate)
        val _ = reply.write {
            work = HostNativeSettlement.UnresolvedMutation
            Refinement.Rejected(HostedEndpointFailure.IO_UNAVAILABLE)
        }
        assertFalse(owner.canUnload())
        assertTrue(admission.idleFor(0))
    }

    @Test
    fun `releasing an idle stop leaves the fence of another transaction`() {
        val admission = HostedApplicationAdmission()
        val owner = HostedApplicationSettlement(admission, identity, { HostNativeSettlement.Settled }, { false })
        val _ = owner.settle(IdeLifecycleCommand.SettleHost("host", "update"))
        var reopened = 0
        owner.releaseIdleStop(seed.transaction) { reopened++ }
        assertEquals(0, reopened)
        assertTrue(owner.canUnload())
    }

    @Test
    fun `a lost idle stop acknowledgment releases only its own fence`() = runBlocking {
        val admission = HostedApplicationAdmission()
        val owner = HostedApplicationSettlement(admission, identity, { HostNativeSettlement.Settled }, { false })
        var exits = 0
        fun attempt() =
            owner.stopIfIdle(seed, { false }) { result ->
                LifecycleReply.afterAcknowledgment(result) { exits++ }
            }
        val failed = attempt()
        assertEquals(IdeLifecycleResult.HostStopRequested("host", "seed", identity), failed.result)
        assertTrue(owner.canUnload())
        val _ = failed.write { Refinement.Rejected(HostedEndpointFailure.IO_UNAVAILABLE) }
        assertEquals(0, exits)
        assertFalse(owner.canUnload())
        assertTrue(admission.idleFor(0))

        val _ = attempt().write { Refinement.Refined(Unit) }
        assertEquals(1, exits)
        assertTrue(owner.canUnload())
    }

    @Test
    fun `a seed stop cannot retire a replacement Host or accept an invalid transaction`() {
        val admission = HostedApplicationAdmission()
        val owner = HostedApplicationSettlement(admission, identity, { HostNativeSettlement.Settled }, { false })
        fun attempt(command: IdeLifecycleCommand.StopHost) =
            owner.stopIfIdle(command, { false }, LifecycleReply.Companion::immediate).result
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.WRONG_HOST), attempt(seed.copy(host = "other")))
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.INVALID_REQUEST),
            attempt(seed.copy(transaction = "")),
        )
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.INVALID_REQUEST),
            attempt(IdeLifecycleCommand.StopHost("host", "normal")),
        )
        assertTrue(admission.idleFor(0))
    }

    @Test
    fun `a settled Host acknowledges stop for the same transaction`() {
        val owner =
            HostedApplicationSettlement(
                HostedApplicationAdmission(),
                identity,
                { HostNativeSettlement.Settled },
                { false },
            )
        assertEquals(
            IdeLifecycleResult.HostSettled("host", "update", identity),
            owner.settle(IdeLifecycleCommand.SettleHost("host", "update")),
        )
        assertEquals(
            IdeLifecycleResult.HostStopRequested("host", "update", identity),
            owner.stop(IdeLifecycleCommand.StopHost("host", "update")),
        )
    }

    @Test
    fun `client completion does not establish native preparation or mutation settlement`() {
        val admission = HostedApplicationAdmission()
        var native = HostNativeSettlement.Busy
        val owner =
            HostedApplicationSettlement(admission, identity, { native }, { native == HostNativeSettlement.Busy })
        val command = IdeLifecycleCommand.SettleHost("host", "update")
        assertEquals(IdeLifecycleResult.HostSettling("host", "update"), owner.settle(command))
        assertFalse(owner.canUnload())
        native = HostNativeSettlement.UnresolvedMutation
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED), owner.settle(command))
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED),
            owner.resume(IdeLifecycleCommand.ResumeHost("host", "update")),
        )
        assertFalse(owner.canUnload())
        native = HostNativeSettlement.Settled
        assertEquals(IdeLifecycleResult.HostSettled("host", "update", identity), owner.settle(command))
        assertTrue(owner.canUnload())
        assertEquals(
            IdeLifecycleResult.HostStopRequested("host", "update", identity),
            owner.stop(IdeLifecycleCommand.StopHost("host", "update")),
        )
        assertEquals(
            IdeLifecycleResult.HostResumed("host", "update"),
            owner.resume(IdeLifecycleCommand.ResumeHost("host", "update")),
        )
        assertFalse(owner.canUnload())
    }

    @Test
    fun `a foreign Host or transaction cannot stop or reopen an admitted Host`() {
        val admission = HostedApplicationAdmission()
        val owner = HostedApplicationSettlement(admission, identity, { HostNativeSettlement.Settled }, { false })
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.WRONG_HOST),
            owner.settle(IdeLifecycleCommand.SettleHost("foreign", "update")),
        )
        assertFalse(admission.fencedAndIdle())
        val _ = owner.settle(IdeLifecycleCommand.SettleHost("host", "update"))
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.PROJECT_BUSY),
            owner.stop(IdeLifecycleCommand.StopHost("host", "foreign")),
        )
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.REQUEST_CONFLICT),
            owner.resume(IdeLifecycleCommand.ResumeHost("host", "foreign")),
        )
        assertTrue(owner.canUnload())
    }
}

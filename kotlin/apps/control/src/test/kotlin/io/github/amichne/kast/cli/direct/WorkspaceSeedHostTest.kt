package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.distribution.cli.WorkspaceSeedStop
import io.github.amichne.kast.protocol.contract.IdeHostBuildIdentity
import io.github.amichne.kast.protocol.contract.IdeHostRuntimeIdentity
import io.github.amichne.kast.protocol.contract.IdeHostStopRequirement
import io.github.amichne.kast.protocol.contract.IdeLifecycleCommand
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WorkspaceSeedHostTest {
    private val identity =
        IdeHostRuntimeIdentity(
            "/idea",
            "/profile",
            42,
            123,
            "host",
            IdeHostBuildIdentity("1.2.3", "a".repeat(40), "b".repeat(40)),
        )

    @Test
    fun `a seed requests exactly one idle stop and awaits exit only after its own acknowledgment`() {
        var requests = 0
        var waits = 0
        val outcome =
            requestIdleSeedStop(
                identity,
                { command ->
                    assertEquals(identity.hostLifetime, command.host)
                    assertEquals(IdeHostStopRequirement.IDLE, command.requirement)
                    requests++
                    acknowledgment(command)
                },
                {
                    waits++
                    true
                },
            )
        assertEquals(WorkspaceSeedStop.EXITED, outcome)
        assertEquals(1, requests)
        assertEquals(1, waits)
    }

    @Test
    fun `a busy or incompatible Host is left alone and a transport failure is inconclusive`() {
        fun request(reason: IdeLifecycleFailure) =
            requestIdleSeedStop(identity, { IdeLifecycleResult.Blocked(reason) }) { error("No exit to await") }

        assertEquals(WorkspaceSeedStop.DECLINED, request(IdeLifecycleFailure.PROJECT_BUSY))
        assertEquals(WorkspaceSeedStop.DECLINED, request(IdeLifecycleFailure.MUTATION_RECOVERY_REQUIRED))
        assertEquals(WorkspaceSeedStop.DECLINED, request(IdeLifecycleFailure.COMPATIBILITY_REJECTED))
        assertEquals(WorkspaceSeedStop.UNCONFIRMED, request(IdeLifecycleFailure.EXCHANGE_DEADLINE_EXCEEDED))
    }

    @Test
    fun `a changed Host identity or transaction and a process that stays alive cannot prove exit`() {
        fun attempt(exchange: (IdeLifecycleCommand.StopHost) -> IdeLifecycleResult) =
            requestIdleSeedStop(identity, exchange) { error("Foreign stop") }
        assertEquals(WorkspaceSeedStop.UNCONFIRMED, attempt { acknowledgment(it).copy(host = "replacement") })
        assertEquals(WorkspaceSeedStop.UNCONFIRMED, attempt { acknowledgment(it).copy(transaction = "other") })
        assertEquals(
            WorkspaceSeedStop.UNCONFIRMED,
            attempt { acknowledgment(it).copy(runtimeIdentity = identity.copy(pid = 43)) },
        )
        assertEquals(WorkspaceSeedStop.UNCONFIRMED, requestIdleSeedStop(identity, ::acknowledgment) { false })
    }

    private fun acknowledgment(command: IdeLifecycleCommand.StopHost) =
        IdeLifecycleResult.HostStopRequested(command.host, command.transaction, identity)
}

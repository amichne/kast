package io.github.amichne.kast.coordinator.runtime

import io.github.amichne.kast.coordinator.ide.HostAttempt
import io.github.amichne.kast.coordinator.ide.HostExchange
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.ide.HostedPresemanticRecovery
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

class RunningHostDemandTest {
    @Test
    fun `a running Host that needs a newer model gets one import and the same operation`() = runTest {
        val fixture = RetryCase()
        val preparations = WorkspacePreparations(this, fixture::open)
        try {
            val rejection = fixture.decode(ModelReloadDocument())
            val answered = HostExchange.Rejected(HostFailure.INVALID_REQUEST)
            val attempts = mutableListOf<HostAttempt>()
            val prepared =
                PreparedWorkspaceDemand(preparations, { fixture.inspected() }) { _, attempt ->
                    attempts += attempt
                    answered
                }
            fun running(first: HostExchange) =
                RunningHostDemand({ _, _ -> WorkspaceDemandResult.Native(first) }, prepared)

            val unavailable = HostExchange.Rejected(HostFailure.HOST_UNAVAILABLE)
            assertEquals(
                WorkspaceDemandResult.Native(unavailable),
                running(unavailable).query(fixture.root, fixture.read),
            )
            assertEquals(0, fixture.opens)

            assertEquals(
                WorkspaceDemandResult.Native(answered),
                running(rejection).query(fixture.root, fixture.read),
            )
            assertEquals(1, fixture.opens)
            val needs = assertInstanceOf<HostedPresemanticRecovery.ModelReload>(rejection.recovery).needs
            assertEquals(
                listOf<HostAttempt>(
                    HostAttempt.AfterImport(fixture.read, needs, HostAttempt.Preparation.MAY_SHARE_AN_IMPORT)
                ),
                attempts,
            )
        } finally {
            preparations.close()
        }
    }
}

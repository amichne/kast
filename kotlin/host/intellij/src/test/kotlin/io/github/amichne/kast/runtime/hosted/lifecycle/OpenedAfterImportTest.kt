package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

class OpenedAfterImportTest {
    private val target = IdeProjectTarget("host", "project", "/workspace")

    /** Records the reload permission of each readiness wait, which answers [result]. */
    private class ScriptedReadiness(private val result: IdeLifecycleResult) {
        val reloadPermissions = mutableListOf<Boolean>()

        suspend fun await(reloadAllowed: Boolean): IdeLifecycleResult {
            reloadPermissions += reloadAllowed
            return result
        }
    }

    @Test
    fun `a completed import settles readiness without another reload instead of reporting Opened at once`() = runTest {
        val readiness = ScriptedReadiness(IdeLifecycleResult.Blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED))

        val result = openedAfterImport(IdeLifecycleResult.Synced(target), awaitReady = readiness::await)

        // The settled readiness result is final: an import alone never reports Opened.
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED), result)
        assertEquals(listOf(false), readiness.reloadPermissions)
    }

    @Test
    fun `an import that leaves a model obligation waits with its one reload allowed`() = runTest {
        val readiness = ScriptedReadiness(IdeLifecycleResult.Opened(target))

        val result =
            openedAfterImport(
                IdeLifecycleResult.Blocked(IdeLifecycleFailure.MODEL_RELOAD_REQUIRED),
                awaitReady = readiness::await,
            )

        assertEquals(IdeLifecycleResult.Opened(target), result)
        assertEquals(listOf(true), readiness.reloadPermissions)
    }

    @Test
    fun `another import failure ends preparation without any readiness wait`() = runTest {
        val failed = IdeLifecycleResult.Blocked(IdeLifecycleFailure.DEADLINE_EXCEEDED)

        assertEquals(failed, openedAfterImport(failed) { fail("no readiness wait may run") })
    }
}

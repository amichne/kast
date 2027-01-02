package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceCapabilityReadiness
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessFixture
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessNextAction
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessReason
import java.nio.file.Path
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** The first full scan after an import can take longer than a read allows, so it belongs to the preparation. */
@OptIn(ExperimentalCoroutinesApi::class)
class ImportedFileScanTest {
    private val facts =
        WorkspaceReadinessFixture(
            (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
        )
    private val target = IdeProjectTarget("host", "project", "/workspace")

    @Test
    fun `preparation completes only after the scan and the indexing that it starts`() = runTest {
        val afterScan = 20_200L until 21_000L
        val readiness = readiness { if (testScheduler.currentTime in afterScan) indexing() else facts.ready() }
        val result = readiness.awaitScanned {
            delay(20_000)
            null
        }
        assertEquals(IdeLifecycleResult.Opened(target), result)
        // Ready settles at 200, the scan ends at 20,200, and indexing ends at 21,000.
        assertEquals(21_200, testScheduler.currentTime)
    }

    @Test
    fun `a scan that fails ends preparation with its own reason`() = runTest {
        val result = readiness { facts.ready() }.awaitScanned { IdeLifecycleFailure.UNSAVED_DOCUMENTS }
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.UNSAVED_DOCUMENTS), result)
    }

    private fun TestScope.readiness(observe: () -> WorkspaceCapabilityReadiness) =
        IdeLifecycleReadiness(
            isDisposed = { false },
            target = target,
            observe = { observe() },
            modelReload = ModelReload.Allowed { error("Readiness cannot select a reload") },
            operation =
                (NativeWorkspacePreparation.admit("parent", 60_000, { testScheduler.currentTime * NANOS_PER_MILLI })
                        as Refinement.Refined)
                    .value,
        )

    private fun indexing() =
        WorkspaceCapabilityReadiness.Pending(
            facts.identity,
            WorkspaceReadinessReason.INDEXING,
            WorkspaceReadinessNextAction.OBSERVE_AGAIN,
        )
}

private const val NANOS_PER_MILLI = 1_000_000L

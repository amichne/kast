package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.distribution.contract.gradle.ManagedImportReuse
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.runtime.hosted.HostedGradleRevision
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceRefreshEffectResult
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceRefreshModelBoundary
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessFixture
import java.nio.file.Path
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ManagedInputRecheckTest {
    private val facts =
        WorkspaceReadinessFixture(
            (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value
        )
    private val target = IdeProjectTarget("host", "project", "/workspace")

    @Test
    fun `a late input event with matching checksums requires fresh observation without reload`() = runTest {
        val revisions = HostedGradleRevision()
        val boundary = WorkspaceRefreshModelBoundary(revisions)
        revisions.changed()
        val events = mutableListOf<String>()
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = {
                        events.add("observe")
                        boundary.readiness(facts.ready())
                    },
                    modelReload = ModelReload.Allowed { error("The current model covers this event") },
                    operation = operation(),
                    recheckInputs = {
                        events.add("compare")
                        boundary.beginInputComparison().matched()
                        Refinement.Refined(ManagedImportReuse.CURRENT)
                    },
                )
                .await()
        assertEquals(IdeLifecycleResult.Opened(target), result)
        // Ready then holds through the settle window: two more observations.
        assertEquals(listOf("observe", "compare", "observe", "observe", "observe"), events)
    }

    @Test
    fun `a late input event restarts the settle window after its comparison`() = runTest {
        val revisions = HostedGradleRevision()
        val boundary = WorkspaceRefreshModelBoundary(revisions)
        var observations = 0
        var comparedAt = -1L
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = {
                        // Ready first, then a late input event interrupts it.
                        if (++observations == 2) revisions.changed()
                        boundary.readiness(facts.ready())
                    },
                    modelReload = ModelReload.Allowed { error("The current model covers this event") },
                    operation = operation(),
                    recheckInputs = {
                        delay(COMPARISON_MILLIS)
                        comparedAt = testScheduler.currentTime
                        boundary.beginInputComparison().matched()
                        Refinement.Refined(ManagedImportReuse.CURRENT)
                    },
                )
                .await()
        assertEquals(IdeLifecycleResult.Opened(target), result)
        // Ready must hold for the whole settle window after the comparison, not since the first Ready.
        assertTrue(testScheduler.currentTime - comparedAt >= SETTLE_MILLIS) {
            "opened ${testScheduler.currentTime - comparedAt} ms after the comparison"
        }
    }

    @Test
    fun `a change during a successful comparison still gets one reload`() = runTest {
        val revisions = HostedGradleRevision()
        val boundary = WorkspaceRefreshModelBoundary(revisions)
        revisions.changed()
        val events = mutableListOf<String>()
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = { boundary.readiness(facts.ready()) },
                    modelReload =
                        ModelReload.Allowed {
                            events.add("reload")
                            boundary.beginOwnedImport().settled(WorkspaceRefreshEffectResult.SUCCEEDED)
                            IdeLifecycleResult.Synced(target)
                        },
                    operation = operation(),
                    recheckInputs = {
                        check(events.isEmpty())
                        events.add("compare")
                        val comparison = boundary.beginInputComparison()
                        revisions.changed()
                        comparison.matched()
                        Refinement.Refined(ManagedImportReuse.CURRENT)
                    },
                )
                .await()
        assertEquals(IdeLifecycleResult.Opened(target), result)
        assertEquals(listOf("compare", "reload"), events)
    }

    @Test
    fun `an unproven comparison imports once and cannot authorize a later input change`() = runTest {
        for (reason in listOf(ManagedImportReuse.INPUTS_CHANGED, ManagedImportReuse.GRADLE_HOME_FILE_UNAVAILABLE)) {
            val revisions = HostedGradleRevision()
            val boundary = WorkspaceRefreshModelBoundary(revisions)
            revisions.changed()
            val events = mutableListOf<String>()
            val result =
                IdeLifecycleReadiness(
                        isDisposed = { false },
                        target = target,
                        observe = { boundary.readiness(facts.ready()) },
                        modelReload =
                            ModelReload.Allowed {
                                events.add("reload")
                                boundary.beginOwnedImport().settled(WorkspaceRefreshEffectResult.SUCCEEDED)
                                revisions.changed()
                                IdeLifecycleResult.Synced(target)
                            },
                        operation = operation(),
                        recheckInputs = {
                            events.add("compare")
                            Refinement.Refined(reason)
                        },
                    )
                    .await()
            assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.MODEL_RELOAD_REQUIRED), result)
            assertEquals(listOf("compare", "reload"), events)
        }
    }

    @Test
    fun `an earlier failed import is never discharged by a checksum comparison`() = runTest {
        val boundary = WorkspaceRefreshModelBoundary(HostedGradleRevision())
        boundary.beginOwnedImport().settled(WorkspaceRefreshEffectResult.FAILED)
        var reloads = 0
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = { boundary.readiness(facts.ready()) },
                    modelReload =
                        ModelReload.Allowed {
                            reloads++
                            boundary.beginOwnedImport().settled(WorkspaceRefreshEffectResult.SUCCEEDED)
                            IdeLifecycleResult.Synced(target)
                        },
                    operation = operation(),
                    recheckInputs = { error("Only a successful import can repair a failed one") },
                )
                .await()
        assertEquals(IdeLifecycleResult.Opened(target), result)
        assertEquals(1, reloads)
    }

    @Test
    fun `a failed VFS refresh blocks both reuse and reload`() = runTest {
        val changes = HostedGradleRevision()
        val boundary = WorkspaceRefreshModelBoundary(changes)
        changes.changed()
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = { boundary.readiness(facts.ready()) },
                    modelReload = ModelReload.Allowed { error("An unrefreshed workspace must not reload") },
                    operation = operation(),
                    recheckInputs = { Refinement.Rejected(IdeLifecycleFailure.UNSAVED_DOCUMENTS) },
                )
                .await()
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.UNSAVED_DOCUMENTS), result)
    }

    @Test
    fun `a slow comparison cannot admit a project after the parent deadline`() = runTest {
        val changes = HostedGradleRevision()
        val boundary = WorkspaceRefreshModelBoundary(changes)
        changes.changed()
        var now = 0L
        val operation = (NativeWorkspacePreparation.admit("parent", 500, { now }) as Refinement.Refined).value
        val result =
            IdeLifecycleReadiness(
                    isDisposed = { false },
                    target = target,
                    observe = { boundary.readiness(facts.ready()) },
                    modelReload = ModelReload.Allowed { error("The parent allowance is exhausted") },
                    operation = operation,
                    recheckInputs = {
                        boundary.beginInputComparison().matched()
                        now = 500_000_000L
                        Refinement.Refined(ManagedImportReuse.CURRENT)
                    },
                )
                .await()
        assertEquals(IdeLifecycleFailure.DEADLINE_EXCEEDED, (result as IdeLifecycleResult.Blocked).reason)
    }

    /** Virtual time drives the allowance and the readiness settle window together. */
    private fun kotlinx.coroutines.test.TestScope.operation(): NativeWorkspacePreparation =
        (NativeWorkspacePreparation.admit("parent", 1000, { testScheduler.currentTime * 1_000_000L })
                as Refinement.Refined)
            .value

    private companion object {
        const val COMPARISON_MILLIS = 150L
        const val SETTLE_MILLIS = 200L
    }
}

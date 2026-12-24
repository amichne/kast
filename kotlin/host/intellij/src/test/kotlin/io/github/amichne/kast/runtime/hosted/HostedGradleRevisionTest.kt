package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceRefreshEffectResult
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessDetail
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class HostedGradleRevisionTest {
    @Test
    fun `an import discharges only changes observed before it began`() {
        val revision = HostedGradleRevision()
        assertEquals(false, revision.pending())
        val initial = revision.beginOwnedImport()
        revision.changed()
        initial.settled(WorkspaceRefreshEffectResult.SUCCEEDED)
        assertEquals(true, revision.pending())
        revision.beginOwnedImport().settled(WorkspaceRefreshEffectResult.SUCCEEDED)
        assertEquals(false, revision.pending())
        revision.changed()
        assertEquals(true, revision.pending())
    }

    @Test
    fun `a failed import leaves the model incomplete until a later import succeeds`() {
        val revision = HostedGradleRevision()
        revision.beginOwnedImport().settled(WorkspaceRefreshEffectResult.FAILED)
        assertEquals(true, revision.pending())
        assertEquals(WorkspaceReadinessDetail.ImportedModelIncomplete, revision.pendingEvidence())
        revision.beginInputComparison().matched()
        assertEquals(true, revision.pending())
        revision.beginOwnedImport().settled(WorkspaceRefreshEffectResult.CANCELLED)
        assertEquals(true, revision.pending())
        revision.beginOwnedImport().settled(WorkspaceRefreshEffectResult.SUCCEEDED)
        assertEquals(false, revision.pending())
        assertEquals(null, revision.pendingEvidence())
    }

    @Test
    fun `only a failed import invalidates the model, and an import that did not run keeps it`() {
        val invalidating =
            WorkspaceRefreshEffectResult.entries.filter { result ->
                HostedGradleRevision().also { it.beginOwnedImport().settled(result) }.pending()
            }
        assertEquals(listOf(WorkspaceRefreshEffectResult.FAILED), invalidating)
    }

    @Test
    fun `an input match discharges only changes observed before the comparison began`() {
        val revision = HostedGradleRevision()
        revision.changed()
        val comparison = revision.beginInputComparison()
        revision.changed()
        comparison.matched()
        assertEquals(true, revision.pending())
        revision.beginInputComparison().matched()
        assertEquals(false, revision.pending())
    }

    @Test
    fun `an input comparison that never matched leaves its changes pending`() {
        val revision = HostedGradleRevision()
        revision.changed()
        val _ = revision.beginInputComparison()
        assertEquals(true, revision.pending())
    }

    @Test
    fun `a later change after a match is pending again`() {
        val revision = HostedGradleRevision()
        revision.changed()
        val comparison = revision.beginInputComparison()
        comparison.matched()
        revision.changed()
        comparison.matched()
        assertEquals(true, revision.pending())
    }

    @Test
    fun `root containment excludes sibling paths`() {
        val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/work/project")) as Refinement.Refined).value
        assertEquals(true, "/work/project/build.gradle.kts".isWithin(root))
        assertEquals(false, "/work/project-other/build.gradle.kts".isWithin(root))
    }
}

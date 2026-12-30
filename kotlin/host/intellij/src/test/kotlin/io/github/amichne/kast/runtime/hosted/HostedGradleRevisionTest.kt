package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ModelInputRevision
import io.github.amichne.kast.runtime.hosted.workspace.ModelInputCoverage
import io.github.amichne.kast.runtime.hosted.workspace.ModelInputDemand
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceRefreshEffectResult
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessDetail
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertInstanceOf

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
    fun `an import answers the request that asked for it although an input changed during the import`() {
        val revision = HostedGradleRevision()
        revision.changed()
        val needs = reload(revision, ModelInputDemand.Latest)
        val import = revision.beginOwnedImport()
        revision.changed()
        import.settled(WorkspaceRefreshEffectResult.SUCCEEDED)
        assertEquals(ModelInputCoverage.Covered, revision.coverage(ModelInputDemand.Before(needs)))
        assertEquals(false, revision.pending(ModelInputDemand.LastImport))
        val later = reload(revision, ModelInputDemand.Latest)
        assertEquals(later, reload(revision, ModelInputDemand.Before(later)))
    }

    @Test
    fun `an import that began before a request or failed does not answer it`() {
        val revision = HostedGradleRevision()
        val early = revision.beginOwnedImport()
        revision.changed()
        val needs = reload(revision, ModelInputDemand.Latest)
        early.settled(WorkspaceRefreshEffectResult.SUCCEEDED)
        assertEquals(needs, reload(revision, ModelInputDemand.Before(needs)))
        revision.beginOwnedImport().settled(WorkspaceRefreshEffectResult.FAILED)
        assertEquals(needs, reload(revision, ModelInputDemand.Before(needs)))
        assertEquals(true, revision.pending(ModelInputDemand.LastImport))
    }

    @Test
    fun `an earlier answer stays usable when the build changed an input during its import`() {
        val revision = HostedGradleRevision()
        revision.changed()
        val needs = reload(revision, ModelInputDemand.Latest)
        importThatWritesAnInput(revision)
        assertEquals(ModelInputCoverage.Covered, revision.coverage(ModelInputDemand.Before(needs)))

        assertEquals(ModelInputCoverage.Covered, revision.coverage(ModelInputDemand.EarlierAnswer))
        assertEquals(true, revision.pending(ModelInputDemand.Latest))
    }

    @Test
    fun `a change after the first read makes the answers of the model out of date`() {
        val revision = HostedGradleRevision()
        revision.changed()
        val needs = reload(revision, ModelInputDemand.Latest)
        importThatWritesAnInput(revision)
        val _ = revision.coverage(ModelInputDemand.Before(needs))
        revision.changed()

        val _ = reload(revision, ModelInputDemand.EarlierAnswer)
        assertEquals(ModelInputCoverage.Covered, revision.coverage(ModelInputDemand.Before(needs)))
        val _ = reload(revision, ModelInputDemand.EarlierAnswer)
    }

    @Test
    fun `a new import has no earlier answer before its first read`() {
        val revision = HostedGradleRevision()
        assertEquals(ModelInputCoverage.Covered, revision.coverage(ModelInputDemand.Latest))
        importThatWritesAnInput(revision)

        val _ = reload(revision, ModelInputDemand.EarlierAnswer)
    }

    @Test
    fun `a failed import leaves no usable answer`() {
        val revision = HostedGradleRevision()
        assertEquals(ModelInputCoverage.Covered, revision.coverage(ModelInputDemand.Latest))
        revision.beginOwnedImport().settled(WorkspaceRefreshEffectResult.FAILED)

        val _ = reload(revision, ModelInputDemand.EarlierAnswer)
    }

    private fun importThatWritesAnInput(revision: HostedGradleRevision) {
        val import = revision.beginOwnedImport()
        revision.changed()
        import.settled(WorkspaceRefreshEffectResult.SUCCEEDED)
    }

    private fun reload(revision: HostedGradleRevision, demand: ModelInputDemand): ModelInputRevision =
        assertInstanceOf<ModelInputCoverage.ReloadRequired>(revision.coverage(demand)).needs

    @Test
    fun `root containment excludes sibling paths`() {
        val root = (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/work/project")) as Refinement.Refined).value
        assertEquals(true, "/work/project/build.gradle.kts".isWithin(root))
        assertEquals(false, "/work/project-other/build.gradle.kts".isWithin(root))
    }
}

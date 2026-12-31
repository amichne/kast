package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.project.Project
import io.github.amichne.kast.runtime.hosted.HostedGradleRevision
import io.github.amichne.kast.runtime.hosted.lifecycle.BuildLogicBeforeImport
import io.github.amichne.kast.runtime.hosted.lifecycle.ImportedBuildLogicEvidence
import io.github.amichne.kast.runtime.hosted.lifecycle.recordManagedGradleImport
import io.github.amichne.kast.runtime.hosted.lifecycle.reindexSeededSources
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.util.concurrent.atomic.AtomicReference

/** One import that Kast starts. Its end records which build logic it read, before a command uses the model. */
internal class OwnedModelImport(
    private val project: Project,
    private val root: CanonicalWorkspaceRoot,
    private val before: BuildLogicBeforeImport,
) {
    private val ticket = AtomicReference<HostedGradleRevision.ImportTicket?>(null)

    fun started(owned: HostedGradleRevision.ImportTicket) = ticket.set(owned)

    /** A command waits for [complete], also when the record of the import fails. */
    fun settle(
        settlement: WorkspaceRefreshSettlement,
        initial: Boolean,
        complete: (WorkspaceRefreshSettlement) -> Unit,
    ) {
        var buildLogic = ImportedBuildLogicEvidence.UNKNOWN
        try {
            if (settlement == WorkspaceRefreshEffectResult.SUCCEEDED) {
                buildLogic = recordManagedGradleImport(project, root, before)
                if (initial) reindexSeededSources(project)
            }
        } finally {
            ticket.get()?.settled(settlement.result, buildLogic)
            complete(settlement)
        }
    }
}

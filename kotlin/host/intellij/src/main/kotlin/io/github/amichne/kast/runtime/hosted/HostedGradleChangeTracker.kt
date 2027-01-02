package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.Disposable
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.events.VFileContentChangeEvent
import com.intellij.openapi.vfs.newvfs.events.VFileCreateEvent
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.openapi.vfs.newvfs.events.VFileMoveEvent
import com.intellij.openapi.vfs.newvfs.events.VFilePropertyChangeEvent
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ModelInputRevision
import io.github.amichne.kast.runtime.hosted.lifecycle.ImportedBuildLogicEvidence
import io.github.amichne.kast.runtime.hosted.workspace.GradleModelInputs
import io.github.amichne.kast.runtime.hosted.workspace.ImportedInputContents
import io.github.amichne.kast.runtime.hosted.workspace.InputContent
import io.github.amichne.kast.runtime.hosted.workspace.ModelInputCoverage
import io.github.amichne.kast.runtime.hosted.workspace.ModelInputDemand
import io.github.amichne.kast.runtime.hosted.workspace.WorkspaceRefreshEffectResult
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceReadinessDetail

/** A changed Gradle input is a presemantic blocker until a native import proves a new model. */
internal class HostedGradleChangeTracker(
    project: Project,
    root: CanonicalWorkspaceRoot,
    private val inputs: () -> GradleModelInputs = { GradleModelInputs.of(project, root) },
) : Disposable {
    private val contents = ImportedInputContents({ inputs().files }) { InputContent.of(project, it) }
    val revision = HostedGradleRevision(contents)
    private val connection = project.messageBus.connect()

    init {
        connection.subscribe(
            VirtualFileManager.VFS_CHANGES,
            object : BulkFileListener {
                override fun after(events: List<VFileEvent>) {
                    if (events.size > MAXIMUM_VFS_EVENTS || affectModel(events)) revision.changed()
                }
            },
        )
    }

    private fun affectModel(events: List<VFileEvent>): Boolean =
        try {
            val inputs = inputs()
            events.any { event ->
                event.changedNames().any(inputs.isListed) ||
                    when (event) {
                        // The first import of a checkout makes `.gradle`, which can also hold a file with a setting.
                        is VFileCreateEvent ->
                            inputs.isBuildCode(event.path) || inputs.at(event.path).any(contents::appeared)
                        else ->
                            event.paths().any { inputs.affectedBy(it) && (it !in inputs.files || contents.changed(it)) }
                    }
            }
        } catch (cancellation: ProcessCanceledException) {
            throw cancellation
        } catch (_: RuntimeException) {
            true
        }

    override fun dispose() = connection.disconnect()

    private companion object {
        const val MAXIMUM_VFS_EVENTS = 4_096
    }
}

/** The names that a directory gets or loses by this event. */
private fun VFileEvent.changedNames(): List<String> =
    when (this) {
        is VFileContentChangeEvent -> emptyList()
        is VFilePropertyChangeEvent -> if (isRename) paths() else emptyList()
        else -> paths()
    }

private fun VFileEvent.paths(): List<String> =
    when (this) {
        is VFileMoveEvent -> listOf(oldPath, newPath)
        is VFilePropertyChangeEvent -> if (isRename) listOf(oldPath, newPath) else listOf(path)
        else -> listOf(path)
    }

internal fun String.isWithin(root: CanonicalWorkspaceRoot): Boolean = this == root.value || startsWith("${root.value}/")

/** An import can discharge only the change revision it observed before starting. */
internal class HostedGradleRevision(
    private val contents: ImportedInputContents = ImportedInputContents({ emptySet() }) { InputContent.Unknown }
) {
    private var current = 0L
    private var imported = 0L
    private var latestOwnedImportCovered: Long? = null
    private var firstRead: FirstRead = FirstRead.None

    /**
     * The revision a failed owned import covered. IntelliJ can apply the partial model of a failed import, so no input
     * match discharges it; only a later successful import does.
     */
    private var failedImportCovered: Long? = null

    @Synchronized fun current(): Long = current

    @Synchronized
    fun pending(demand: ModelInputDemand = ModelInputDemand.Latest): Boolean =
        failedImportCovered != null || required(demand) > imported

    private fun required(demand: ModelInputDemand): Long =
        when (demand) {
            ModelInputDemand.Latest -> current
            ModelInputDemand.LastImport -> imported
            ModelInputDemand.EarlierAnswer ->
                when (val first = firstRead) {
                    FirstRead.None -> current
                    is FirstRead.Admitted -> if (current == first.revision) imported else current
                }
            is ModelInputDemand.Before -> demand.request.value
        }

    /** Admits one read. The first admitted read of a model fixes the changes that its answers can have. */
    @Synchronized
    fun coverage(demand: ModelInputDemand): ModelInputCoverage =
        if (pending(demand)) ModelInputCoverage.ReloadRequired(admitted(required(demand)))
        else {
            if (firstRead == FirstRead.None) firstRead = FirstRead.Admitted(current)
            ModelInputCoverage.Covered
        }

    @Synchronized fun changesSoFar(): ModelInputDemand.Before = ModelInputDemand.Before(admitted(current))

    private fun admitted(revision: Long): ModelInputRevision =
        when (val parsed = ModelInputRevision.parse(revision)) {
            is Refinement.Refined -> parsed.value
            is Refinement.Rejected -> error("The revision counts up from zero")
        }

    @Synchronized
    fun pendingEvidence(demand: ModelInputDemand = ModelInputDemand.Latest): WorkspaceReadinessDetail? =
        when {
            failedImportCovered != null -> WorkspaceReadinessDetail.ImportedModelIncomplete
            required(demand) > imported ->
                WorkspaceReadinessDetail.PendingModelInputs(current, imported, latestOwnedImportCovered)
            else -> null
        }

    @Synchronized
    fun changed() {
        if (current != Long.MAX_VALUE) current++
    }

    fun beginOwnedImport(): ImportTicket {
        contents.importBegins()
        return captureOwnedImport()
    }

    @Synchronized
    private fun captureOwnedImport(): ImportTicket {
        latestOwnedImportCovered = current
        return ImportTicket.capture(this)
    }

    /** Capture before reading Gradle inputs; a later match with the imported model discharges only this revision. */
    @Synchronized fun beginInputComparison(): InputComparison = InputComparison.capture(this)

    @Synchronized
    private fun acknowledge(startedAt: Long) {
        firstRead = FirstRead.None
        imported = maxOf(imported, startedAt)
    }

    @Synchronized
    private fun importSucceeded(startedAt: Long) {
        acknowledge(startedAt)
        if (failedImportCovered?.let { startedAt >= it } == true) failedImportCovered = null
    }

    @Synchronized
    private fun importFailed(startedAt: Long) {
        failedImportCovered = maxOf(failedImportCovered ?: startedAt, startedAt)
    }

    /** The first read of the imported model, with the changes that the Host knew then. */
    private sealed interface FirstRead {
        data object None : FirstRead

        data class Admitted(val revision: Long) : FirstRead
    }

    /**
     * A file event can report a Gradle input whose content still matches the imported model, such as a fresh checkout
     * of the same commit. Only a checksum match observed after this capture may discharge it; changes after the capture
     * stay pending.
     */
    class InputComparison private constructor(private val owner: HostedGradleRevision, private val covered: Long) {
        private val settled = java.util.concurrent.atomic.AtomicBoolean(false)

        fun matched() {
            if (!settled.compareAndSet(false, true)) return
            owner.contents.forget()
            owner.acknowledge(covered)
        }

        companion object {
            internal fun capture(owner: HostedGradleRevision): InputComparison = InputComparison(owner, owner.current())
        }
    }

    /** Only this owner can capture coverage; one terminal settlement may discharge only that captured revision. */
    class ImportTicket private constructor(private val owner: HostedGradleRevision, private val covered: Long) {
        private val settled = java.util.concurrent.atomic.AtomicBoolean(false)

        fun settled(
            result: WorkspaceRefreshEffectResult,
            buildLogic: ImportedBuildLogicEvidence = ImportedBuildLogicEvidence.UNKNOWN,
        ) {
            if (result == WorkspaceRefreshEffectResult.RETIRED) return
            if (!settled.compareAndSet(false, true)) return
            if (result != WorkspaceRefreshEffectResult.SUCCEEDED) owner.contents.forget()
            when (result) {
                WorkspaceRefreshEffectResult.SUCCEEDED -> {
                    owner.importSucceeded(covered)
                    when (buildLogic) {
                        // The first import has no files to watch, so this can be the only sign of the change.
                        ImportedBuildLogicEvidence.CHANGED_DURING_IMPORT -> owner.changed()
                        ImportedBuildLogicEvidence.RECORDED,
                        ImportedBuildLogicEvidence.UNKNOWN -> Unit
                    }
                }
                WorkspaceRefreshEffectResult.FAILED -> owner.importFailed(covered)
                // These imports did not run to a model, so the model they found stays as it was.
                WorkspaceRefreshEffectResult.BUSY,
                WorkspaceRefreshEffectResult.UNSAVED_DOCUMENTS,
                WorkspaceRefreshEffectResult.UNLINKED_BUILD,
                WorkspaceRefreshEffectResult.ROOT_UNAVAILABLE,
                WorkspaceRefreshEffectResult.CANCELLED,
                WorkspaceRefreshEffectResult.DISPOSED,
                WorkspaceRefreshEffectResult.RETIRED -> Unit
            }
        }

        companion object {
            internal fun capture(owner: HostedGradleRevision): ImportTicket = ImportTicket(owner, owner.current())
        }
    }
}

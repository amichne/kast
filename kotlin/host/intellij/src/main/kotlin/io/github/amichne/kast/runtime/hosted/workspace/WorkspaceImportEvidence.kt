package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.build.events.MessageEvent
import com.intellij.execution.process.ProcessOutputType
import com.intellij.openapi.application.PathManager
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.model.task.ExternalSystemTaskNotificationEvent
import com.intellij.openapi.externalSystem.model.task.event.ExternalSystemBuildEvent
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** What one import reported about its own failure. A failed import settles with this reason. */
internal class WorkspaceImportEvidence(private val root: CanonicalWorkspaceRoot) {
    private val syncErrors = WorkspaceImportSyncErrors()
    private val gradleReport = WorkspaceImportGradleReport()
    private val failed = AtomicReference<WorkspaceImportRejected?>(null)

    fun record(event: ExternalSystemTaskNotificationEvent) {
        val message = (event as? ExternalSystemBuildEvent)?.buildEvent as? MessageEvent ?: return
        if (message.kind == MessageEvent.Kind.ERROR) syncErrors.record(message.message)
    }

    fun record(text: String, output: ProcessOutputType) {
        if (output.isStderr) gradleReport.append(text)
    }

    /** Keeps the first failure of the import and records it in the Host log. */
    fun reject(failure: Throwable?) {
        val observation = importFailureObservation(failure, Path.of(root.value), syncErrors, gradleReport.failure())
        val rejected = WorkspaceImportRejected(observation.rejection(PathManager.getLogDir().resolve(HOST_LOG)))
        if (failed.compareAndSet(null, rejected))
            Logger.getInstance(WorkspaceImportEvidence::class.java)
                .info("kast_workspace_import_failure " + Json.encodeToString(observation))
    }

    fun settle(result: WorkspaceRefreshEffectResult): WorkspaceRefreshSettlement =
        if (result == WorkspaceRefreshEffectResult.FAILED) failed.get() ?: result else result

    private companion object {
        const val HOST_LOG = "idea.log"
    }
}

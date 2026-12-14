package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.readAction
import com.intellij.openapi.externalSystem.ExternalSystemAutoImportAware
import com.intellij.openapi.externalSystem.autoimport.AutoImportProjectTracker
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTracker
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.externalSystem.util.calculateCrc
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.newvfs.RefreshQueue
import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironment
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.runtime.hosted.HostedEndpointService
import io.github.amichne.kast.runtime.hosted.workspace.ImportedRootBuild
import io.github.amichne.kast.runtime.hosted.workspace.IntellijWorkspaceRefreshPort
import io.github.amichne.kast.runtime.hosted.workspace.MANAGED_GRADLE_IMPORT_ARGUMENTS
import io.github.amichne.kast.runtime.hosted.workspace.importedRootBuild
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.IntellijModuleJdkBindings
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkBinding
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkFailure
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkStage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What a saved imported model depends on beyond its build files. A Kast upgrade keeps the model only when its Gradle
 * arguments and Gradle JVM are unchanged; the store also requires the same IDE build.
 */
@Serializable
private data class ManagedImportIdentity(
    val root: String,
    val timestamp: Long,
    val environment: String,
    val arguments: String,
    val gradleJavaHome: String,
)

private const val LAST_MANAGED_IMPORT = "kast.managed.gradle.import.v1"

/** The saved imported model of a managed Host, as far as reuse can depend on it. */
private sealed interface ManagedImport {
    data object Absent : ManagedImport

    /** An earlier import kept only its included builds; the root build stopped during configuration. */
    data object RootBuildMissing : ManagedImport

    data class Saved(val identity: ManagedImportIdentity) : ManagedImport
}

private fun managedImport(project: Project, root: CanonicalWorkspaceRoot): ManagedImport {
    val host = ManagedHeadlessHost.current() ?: return ManagedImport.Absent
    val model =
        ProjectDataManager.getInstance()
            .getExternalProjectData(project, IntellijWorkspaceRefreshPort.GRADLE, root.value)
            ?: return ManagedImport.Absent
    val stamp = model.lastSuccessfulImportTimestamp
    if (stamp <= 0 || stamp != model.lastImportTimestamp) return ManagedImport.Absent
    when (importedRootBuild(model.externalProjectStructure)) {
        ImportedRootBuild.NO_STRUCTURE -> return ManagedImport.Absent
        ImportedRootBuild.ROOT_MODULE_MISSING -> return ManagedImport.RootBuildMissing
        ImportedRootBuild.IMPORTED -> Unit
    }
    val environment = host.environment.gradleImportEnvironmentIdentity ?: GradleImportEnvironment.Empty.identity.value
    return ManagedImport.Saved(
        ManagedImportIdentity(
            root.value,
            stamp,
            environment,
            MANAGED_GRADLE_IMPORT_ARGUMENTS,
            host.environment.gradleJavaHome.toString(),
        )
    )
}

internal fun recordManagedGradleImport(project: Project, root: CanonicalWorkspaceRoot) {
    when (val import = managedImport(project, root)) {
        ManagedImport.Absent,
        ManagedImport.RootBuildMissing -> Unit
        is ManagedImport.Saved ->
            PropertiesComponent.getInstance(project).setValue(LAST_MANAGED_IMPORT, Json.encodeToString(import.identity))
    }
}

internal enum class ManagedImportReuse {
    CURRENT,
    NO_IMPORTED_MODEL,

    /** The saved model lacks the root build, so the reads that need it cannot answer; the import must run again. */
    ROOT_BUILD_MISSING,
    IMPORT_IDENTITY_CHANGED,
    TRACKER_UNAVAILABLE,
    INPUTS_UNAVAILABLE,

    /** An input outside the workspace root was not refreshed by its exact path, so its checksum is unproven. */
    EXTERNAL_INPUTS_UNREFRESHED,
    DIRTY,
    INPUTS_CHANGED,

    /**
     * A module names a JDK that this profile does not register. A rebuilt generation keeps the imported model but
     * starts without the retired profile's SDK table, so a toolchain JDK name stays unbound; the import binds it again.
     */
    MODULE_JDK_UNRESOLVED,
}

/** Compare the native import's saved checksums with the current Gradle settings after the VFS refresh. */
internal suspend fun managedGradleImportReuse(
    project: Project,
    root: CanonicalWorkspaceRoot,
    refreshExternal: suspend (List<String>) -> ExternalGradleInputRefresh,
): ManagedImportReuse {
    val identity =
        when (val import = managedImport(project, root)) {
            ManagedImport.Absent -> return ManagedImportReuse.NO_IMPORTED_MODEL
            ManagedImport.RootBuildMissing -> return ManagedImportReuse.ROOT_BUILD_MISSING
            is ManagedImport.Saved -> import.identity
        }
    if (PropertiesComponent.getInstance(project).getValue(LAST_MANAGED_IMPORT) != Json.encodeToString(identity))
        return ManagedImportReuse.IMPORT_IDENTITY_CHANGED
    val gradle = IntellijWorkspaceRefreshPort.GRADLE
    val tracker =
        ExternalSystemProjectTracker.getInstance(project) as? AutoImportProjectTracker
            ?: return ManagedImportReuse.TRACKER_UNAVAILABLE
    val saved = tracker.state.projectData[gradle.id]?.get(root.value) ?: return ManagedImportReuse.TRACKER_UNAVAILABLE
    val settings = saved.settingsTracker ?: return ManagedImportReuse.INPUTS_UNAVAILABLE
    if (saved.isDirty || settings.isDirty) return ManagedImportReuse.DIRTY
    if (settings.settingsFiles.isEmpty()) return ManagedImportReuse.INPUTS_UNAVAILABLE
    val inputs = compareGradleSettings(project, root, settings.settingsFiles, refreshExternal)
    if (inputs != ManagedImportReuse.CURRENT) return inputs
    return moduleJdkReuse(project)
}

/**
 * A saved model whose modules name an unregistered JDK is not reused: the import registers the JDK the build declares,
 * and unknown.sdk.auto stays off, so no machine JDK stands in. Other missing-JDK causes would survive an import; the
 * diagnostic boundary qualifies their files instead of re-importing on every open.
 */
private suspend fun moduleJdkReuse(project: Project): ManagedImportReuse {
    val bindings = readAction { ModuleManager.getInstance(project).modules.map(IntellijModuleJdkBindings::observe) }
    IntellijModuleJdkBindings.log(ModuleJdkStage.IMPORT_REUSE, bindings)
    return if (bindings.any { it.unregistered() }) ManagedImportReuse.MODULE_JDK_UNRESOLVED
    else ManagedImportReuse.CURRENT
}

private fun ModuleJdkBinding.unregistered(): Boolean =
    when (this) {
        is ModuleJdkBinding.Resolved,
        is ModuleJdkBinding.NotRequired -> false
        is ModuleJdkBinding.Unresolved ->
            when (failure) {
                is ModuleJdkFailure.Unregistered -> true
                ModuleJdkFailure.Undeclared,
                is ModuleJdkFailure.NotJava,
                is ModuleJdkFailure.WithoutClasses -> false
            }
    }

private suspend fun compareGradleSettings(
    project: Project,
    root: CanonicalWorkspaceRoot,
    savedChecksums: Map<String, Long>,
    refreshExternal: suspend (List<String>) -> ExternalGradleInputRefresh,
): ManagedImportReuse {
    val gradle = IntellijWorkspaceRefreshPort.GRADLE
    val awareness =
        ExternalSystemApiUtil.getManager(gradle) as? ExternalSystemAutoImportAware
            ?: return ManagedImportReuse.INPUTS_UNAVAILABLE
    val files = readAction { awareness.getAffectedExternalProjectFiles(root.value, project) }
    val inputs = files.filterNot { java.nio.file.Files.notExists(it.toPath()) }.map { it.path }
    val local = LocalFileSystem.getInstance()
    return compareGradleInputChecksums(savedChecksums, inputs, root, refreshExternal) { paths ->
        readAction {
            val current = paths.map { local.findFileByIoFile(java.io.File(it)) ?: return@readAction null }
            current.associate { it.path to it.calculateCrc(project, gradle) }
        }
    }
}

/**
 * Refreshes the exact input files outside the workspace root within the preparation allowance. The root's lifecycle
 * refresh never covers them, and the file system view may hold their content from before the Host stopped.
 */
internal suspend fun refreshExternalGradleInputs(
    paths: List<String>,
    operation: NativeWorkspacePreparation,
): ExternalGradleInputRefresh {
    val remaining =
        when (val admitted = operation.remaining()) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return ExternalGradleInputRefresh.UNREFRESHED
        }
    return withTimeoutOrNull(remaining.duration) {
        val local = LocalFileSystem.getInstance()
        val files = paths.map {
            local.refreshAndFindFileByNioFile(java.nio.file.Path.of(it))
                ?: return@withTimeoutOrNull ExternalGradleInputRefresh.UNREFRESHED
        }
        val refreshed = CompletableDeferred<Unit>()
        VfsUtil.markDirty(false, false, *files.toTypedArray())
        RefreshQueue.getInstance().refresh(true, false, { refreshed.complete(Unit) }, *files.toTypedArray())
        refreshed.await()
        if (files.all { it.isValid }) ExternalGradleInputRefresh.REFRESHED else ExternalGradleInputRefresh.UNREFRESHED
    } ?: ExternalGradleInputRefresh.UNREFRESHED
}

/** A current imported model also settles the Gradle input changes observed before its checksums were read. */
internal suspend fun admitManagedImportReuse(
    project: Project,
    root: CanonicalWorkspaceRoot,
    endpoint: HostedEndpointService,
    operation: NativeWorkspacePreparation,
): ManagedImportReuse {
    val comparison = endpoint.lifecycleModelInputComparison()
    val reuse = managedGradleImportReuse(project, root) { refreshExternalGradleInputs(it, operation) }
    com.intellij.openapi.diagnostic.Logger.getInstance(IdeLifecycleNative::class.java)
        .info("kast_managed_import_reuse outcome=$reuse")
    if (reuse == ManagedImportReuse.CURRENT && comparison is Refinement.Refined) comparison.value.matched()
    return reuse
}

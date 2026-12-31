package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.roots.ModuleRootManager
import com.intellij.openapi.roots.OrderEnumerator
import com.intellij.openapi.roots.ProjectRootManager
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * The refresh plan depends only on the project model, the linked Gradle modules, the version catalogs that the last
 * import saw, and which planned paths exist. The root-model count covers source and library roots; the VFS structure
 * count covers every create, delete, move, and rename, so an unchanged key proves the earlier plan's inputs and
 * existence checks are unchanged.
 */
internal data class WorkspaceRefreshPlanKey(
    val rootModel: Long,
    val vfsStructure: Long,
    val linkedModules: Set<String>?,
    val lastImport: Long?,
    val buildSettings: BuildLogicSettings = BuildLogicSettings(),
)

/** One planned refresh: its sessions, its libraries, and the bounded counts the Host log records. */
internal class WorkspaceRefreshPlan(
    val sessions: List<RefreshSessionRoots>,
    val libraries: LibraryFiles,
    /** Gradle model inputs that no session covers. */
    val outsideInputs: List<Path>,
    val observation: WorkspaceRefreshScopeObservation,
) {
    /** What the IDE must have loaded before the refresh. The watcher decides only about [sessions]. */
    val coveredSessions: List<RefreshSessionRoots>
        get() = sessions + RefreshSessionRoots(recursive = true, libraries.outsideDirectories)

    /** Runs after the sessions, off the EDT and outside a read action. */
    fun refreshOutsideSessions(refresh: LibraryRefresh) {
        refreshModelInputs(outsideInputs)
        refresh.refresh(libraries)
    }
}

/** One reusable plan per refresh port. Confined to the EDT, where read preparation plans its refresh. */
internal class WorkspaceRefreshPlanCache {
    private var cached: Pair<WorkspaceRefreshPlanKey, WorkspaceRefreshPlan>? = null

    /** The refresh of [directory] and of the libraries, planned once per project model and VFS structure. */
    fun plan(project: Project, root: CanonicalWorkspaceRoot, directory: VirtualFile): WorkspaceRefreshPlan =
        importedRefreshSessions(project = project, root = root, directory = directory, cache = this)

    fun plan(key: WorkspaceRefreshPlanKey, compute: () -> WorkspaceRefreshPlan): WorkspaceRefreshPlan {
        val reused = cached?.takeIf { (cachedKey, plan) ->
            cachedKey == key && plan.sessions.all { session -> session.roots.all(VirtualFile::isValid) }
        }
        if (reused != null)
            return WorkspaceRefreshPlan(
                sessions = reused.second.sessions,
                libraries = reused.second.libraries,
                outsideInputs = reused.second.outsideInputs,
                observation = reused.second.observation.copy(planning = WorkspaceRefreshPlanning.REUSED),
            )
        val computed = compute()
        cached = key to computed
        return computed
    }
}

/**
 * Without a native watcher every refreshed root is re-listed, so read preparation refreshes imported inputs only. Runs
 * on the EDT after the root resolved; the result always has at least one session with at least one root.
 */
internal fun importedRefreshSessions(
    project: Project,
    root: CanonicalWorkspaceRoot,
    directory: VirtualFile,
    cache: WorkspaceRefreshPlanCache,
): WorkspaceRefreshPlan {
    val plan =
        cache.plan(planKey(project, root)) {
            val files = LocalFileSystem.getInstance()
            val found = HashMap<String, VirtualFile?>()
            val modelInputs = GradleModelInputs.of(project, root)
            val (inputs, libraries) =
                ReadAction.compute<Pair<WorkspaceRefreshInputs, LibraryFiles>, RuntimeException> {
                    workspaceRefreshInputs(project, root, modelInputs) to LibraryFiles.of(project, root)
                }
            val scope = planWorkspaceRefresh(root, inputs) { found.getOrPut(it) { files.findFileByPath(it) } != null }
            WorkspaceRefreshPlan(
                sessions = resolveSessions(scope, found, root, directory),
                libraries = libraries,
                outsideInputs = modelInputs.outside(root),
                observation = scope.observation(libraries),
            )
        }
    Logger.getInstance(IntellijWorkspaceRefreshPort::class.java)
        .info("kast_vfs_refresh_scope " + Json.encodeToString(plan.observation))
    return plan
}

private fun planKey(project: Project, root: CanonicalWorkspaceRoot): WorkspaceRefreshPlanKey =
    WorkspaceRefreshPlanKey(
        rootModel = ProjectRootManager.getInstance(project).modificationCount,
        vfsStructure = VirtualFileManager.getInstance().structureModificationCount,
        linkedModules =
            ExternalSystemApiUtil.getManager(IntellijWorkspaceRefreshPort.GRADLE)?.let {
                ExternalSystemApiUtil.getSettings(project, IntellijWorkspaceRefreshPort.GRADLE)
                    .getLinkedProjectSettings(root.value)
                    ?.modules
                    ?.toSet()
            },
        lastImport =
            ExternalSystemApiUtil.getManager(IntellijWorkspaceRefreshPort.GRADLE)?.let {
                ProjectDataManager.getInstance()
                    .getExternalProjectData(project, IntellijWorkspaceRefreshPort.GRADLE, root.value)
                    ?.lastImportTimestamp
            },
        buildSettings = project.watchedBuildSettings,
    )

private fun resolveSessions(
    scope: WorkspaceRefreshScope,
    found: Map<String, VirtualFile?>,
    root: CanonicalWorkspaceRoot,
    directory: VirtualFile,
): List<RefreshSessionRoots> =
    when (scope) {
        WorkspaceRefreshScope.WholeWorkspace -> listOf(RefreshSessionRoots(recursive = true, listOf(directory)))
        is WorkspaceRefreshScope.Imported -> {
            fun resolve(paths: List<String>) = paths.map {
                if (it == root.value) directory else checkNotNull(found[it])
            }
            listOf(
                    RefreshSessionRoots(recursive = false, resolve(scope.flat)),
                    RefreshSessionRoots(recursive = true, resolve(scope.recursive)),
                )
                .filter { it.roots.isNotEmpty() }
        }
    }

/** Imported ownership as declared by the project model and Gradle settings; reads no file content. */
private fun workspaceRefreshInputs(
    project: Project,
    root: CanonicalWorkspaceRoot,
    modelInputs: GradleModelInputs,
): WorkspaceRefreshInputs {
    val sourceRoots =
        ModuleManager.getInstance(project).modules.flatMap { module ->
            ModuleRootManager.getInstance(module).contentEntries.flatMap { entry ->
                entry.sourceFolders.map { VfsUtilCore.urlToPath(it.url) }
            }
        }
    val libraries = OrderEnumerator.orderEntries(project).withoutSdk().librariesOnly()
    val libraryRoots =
        (libraries.classes().roots + libraries.sources().roots).mapNotNull { library ->
            VfsUtil.getLocalFile(library).takeIf { it.isInLocalFileSystem }?.path
        }
    val linked =
        ExternalSystemApiUtil.getManager(IntellijWorkspaceRefreshPort.GRADLE)?.let {
            ExternalSystemApiUtil.getSettings(project, IntellijWorkspaceRefreshPort.GRADLE)
                .getLinkedProjectSettings(root.value)
        }
    return WorkspaceRefreshInputs(
        sourceRoots = sourceRoots,
        libraryRoots = libraryRoots,
        modelDirectories =
            (linked?.modules.orEmpty() + modelInputs.directories.map(Path::toString)).map(
                FileUtil::toSystemIndependentName
            ),
        modelFiles = modelInputs.files,
    )
}

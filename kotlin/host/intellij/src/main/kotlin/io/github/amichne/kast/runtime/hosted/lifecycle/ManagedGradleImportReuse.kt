package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.ide.trustedProjects.TrustedProjects
import com.intellij.ide.util.PropertiesComponent
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.externalSystem.ExternalSystemAutoImportAware
import com.intellij.openapi.externalSystem.autoimport.AutoImportProjectTracker
import com.intellij.openapi.externalSystem.autoimport.ExternalSystemProjectTracker
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.LibraryPathType
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.project.ProjectDataManager
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.externalSystem.util.calculateCrc
import com.intellij.openapi.module.ModuleManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.limits.FileSizeLimit
import com.intellij.platform.eel.provider.LocalEelDescriptor
import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironment
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.runtime.hosted.HostedEndpointService
import io.github.amichne.kast.runtime.hosted.isWithin
import io.github.amichne.kast.runtime.hosted.workspace.ImportedRootBuild
import io.github.amichne.kast.runtime.hosted.workspace.IntellijWorkspaceRefreshPort
import io.github.amichne.kast.runtime.hosted.workspace.MANAGED_GRADLE_IMPORT_ARGUMENTS
import io.github.amichne.kast.runtime.hosted.workspace.importedRootBuild
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.intellij.read.IntellijModuleJdkBindings
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkBinding
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkFailure
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkStage
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlin.io.path.extension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import org.jetbrains.plugins.gradle.properties.GradlePropertiesFile
import org.jetbrains.plugins.gradle.settings.GradleSettings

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

    data class Saved(val identity: ManagedImportIdentity, val structure: DataNode<ProjectData>) : ManagedImport
}

private fun managedImport(project: Project, root: CanonicalWorkspaceRoot): ManagedImport {
    val host = ManagedHeadlessHost.current() ?: return ManagedImport.Absent
    val model =
        ProjectDataManager.getInstance()
            .getExternalProjectData(project, IntellijWorkspaceRefreshPort.GRADLE, root.value)
            ?: return ManagedImport.Absent
    val stamp = model.lastSuccessfulImportTimestamp
    if (stamp <= 0 || stamp != model.lastImportTimestamp) return ManagedImport.Absent
    val structure = model.externalProjectStructure ?: return ManagedImport.Absent
    when (importedRootBuild(structure)) {
        ImportedRootBuild.NO_STRUCTURE -> return ManagedImport.Absent
        ImportedRootBuild.ROOT_MODULE_MISSING -> return ManagedImport.RootBuildMissing
        ImportedRootBuild.IMPORTED -> Unit
    }
    val environment = host.environment.gradleImportEnvironmentIdentity ?: GradleImportEnvironment.Empty.identity.value
    return ManagedImport.Saved(
        ManagedImportIdentity(
            root = root.value,
            timestamp = stamp,
            environment = environment,
            arguments = MANAGED_GRADLE_IMPORT_ARGUMENTS,
            gradleJavaHome = host.environment.gradleJavaHome.toString(),
        ),
        structure,
    )
}

internal fun recordManagedGradleImport(project: Project, root: CanonicalWorkspaceRoot) {
    // The import replaced any moved model, so the donor's checksums no longer describe the saved one.
    RelocatedGradleModels.replaced(root)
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
    USER_PROPERTIES_UNAVAILABLE,
    DIRTY,
    INPUTS_CHANGED,
    CACHED_LIBRARY_UNAVAILABLE,

    /**
     * A module names a JDK that this profile does not register. A rebuilt generation keeps the imported model but
     * starts without the retired profile's SDK table, so a toolchain JDK name stays unbound; the import binds it again.
     */
    MODULE_JDK_UNRESOLVED,

    /**
     * A root the imported model owns holds source on disk, but the IDE model has no root there: the directory did not
     * exist at import, as a generated source directory before its first build. Every query whose scope meets the root
     * is rejected until an import adds it, and unchanged build files would otherwise keep this model.
     */
    SOURCE_ROOT_UNIMPORTED,

    /** The imported source roots could not be set against the IDE model, so no unread source can be ruled out. */
    SOURCE_ROOTS_UNOBSERVED,
}

/** Compare the native import's saved checksums with the current Gradle settings after the VFS refresh. */
internal suspend fun managedGradleImportReuse(project: Project, root: CanonicalWorkspaceRoot): ManagedImportReuse {
    val imported =
        when (val import = managedImport(project, root)) {
            ManagedImport.Absent -> return ManagedImportReuse.NO_IMPORTED_MODEL
            ManagedImport.RootBuildMissing -> return ManagedImportReuse.ROOT_BUILD_MISSING
            is ManagedImport.Saved -> import
        }
    val recorded = PropertiesComponent.getInstance(project).getValue(LAST_MANAGED_IMPORT)
    if (recorded != Json.encodeToString(imported.identity)) return ManagedImportReuse.IMPORT_IDENTITY_CHANGED
    val checksums =
        when (val tracked = trackedGradleInputs(project, root)) {
            is Refinement.Refined -> GradleInputEvidence.Tracked(tracked.value)
            is Refinement.Rejected ->
                RelocatedGradleModels.inputs(root)?.let(GradleInputEvidence::Relocated) ?: return tracked.failure
        }
    when (checksums) {
        is GradleInputEvidence.Tracked -> Unit
        is GradleInputEvidence.Relocated ->
            if (readAction { ModuleManager.getInstance(project).modules.isEmpty() })
                return ManagedImportReuse.NO_IMPORTED_MODEL
    }
    val inputs = compareGradleInputs(project, root, checksums.checksums, imported.structure)
    if (inputs != ManagedImportReuse.CURRENT) return inputs
    val jdk = moduleJdkReuse(project)
    val reuse = if (jdk == ManagedImportReuse.CURRENT) sourceRootReuse(project, root) else jdk
    when (checksums) {
        is GradleInputEvidence.Tracked -> Unit
        is GradleInputEvidence.Relocated ->
            if (reuse == ManagedImportReuse.CURRENT) RelocatedGradleModels.announceSynchronized(project, root)
    }
    return reuse
}

/** Where the checksums of the saved model's Gradle inputs come from. */
private sealed interface GradleInputEvidence {
    val checksums: Map<String, Long>

    /** IntelliJ's project tracker saved them at the last successful import in this workspace. */
    data class Tracked(override val checksums: Map<String, Long>) : GradleInputEvidence

    /** A sibling's tracker saved them; the model moved here before the project opened. */
    data class Relocated(val inputs: RelocatedGradleInputs) : GradleInputEvidence {
        override val checksums: Map<String, Long>
            get() = inputs.checksums
    }
}

private fun trackedGradleInputs(
    project: Project,
    root: CanonicalWorkspaceRoot,
): Refinement<Map<String, Long>, ManagedImportReuse> {
    val gradle = IntellijWorkspaceRefreshPort.GRADLE
    val tracker =
        ExternalSystemProjectTracker.getInstance(project) as? AutoImportProjectTracker
            ?: return Refinement.Rejected(ManagedImportReuse.TRACKER_UNAVAILABLE)
    val saved =
        tracker.state.projectData[gradle.id]?.get(root.value)
            ?: return Refinement.Rejected(ManagedImportReuse.TRACKER_UNAVAILABLE)
    val settings = saved.settingsTracker ?: return Refinement.Rejected(ManagedImportReuse.INPUTS_UNAVAILABLE)
    if (saved.isDirty || settings.isDirty) return Refinement.Rejected(ManagedImportReuse.DIRTY)
    if (settings.settingsFiles.isEmpty()) return Refinement.Rejected(ManagedImportReuse.INPUTS_UNAVAILABLE)
    return Refinement.Refined(settings.settingsFiles)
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

private suspend fun compareGradleInputs(
    project: Project,
    root: CanonicalWorkspaceRoot,
    savedChecksums: Map<String, Long>,
    structure: DataNode<ProjectData>,
): ManagedImportReuse {
    val gradle = IntellijWorkspaceRefreshPort.GRADLE
    val awareness =
        ExternalSystemApiUtil.getManager(gradle) as? ExternalSystemAutoImportAware
            ?: return ManagedImportReuse.INPUTS_UNAVAILABLE
    val (files, userProperties) =
        readAction {
            awareness.getAffectedExternalProjectFilePaths(root.value, project) to gradleUserProperties(project)
        }
    val settings = compareGradleSettings(project, root, files, userProperties, savedChecksums)
    if (settings != ManagedImportReuse.CURRENT) return settings
    return withContext(Dispatchers.IO) { cachedGradleLibraryReuse(structure, userProperties.resolveSibling("caches")) }
}

private fun gradleUserProperties(project: Project): Path =
    GradlePropertiesFile.getPropertyPathInGradleUserHome(
        GradleSettings.getInstance(project).serviceDirectoryPath,
        LocalEelDescriptor,
    )

private fun gradleLibraryJars(structure: DataNode<ProjectData>, cache: Path): Sequence<Path> =
    ExternalSystemApiUtil.findAllRecursively(structure, ProjectKeys.LIBRARY_DEPENDENCY)
        .asSequence()
        .flatMap { it.data.target.getPaths(LibraryPathType.BINARY) }
        .filter { it.endsWith(".jar", ignoreCase = true) }
        .distinct()
        .map { cache.fileSystem.getPath(it).normalize() }
        .filter { it.startsWith(cache) }

/** Gradle can recreate evicted binary JARs at import. The settings tracker does not watch these files. */
internal fun cachedGradleLibraryReuse(structure: DataNode<ProjectData>, cache: Path): ManagedImportReuse =
    if (gradleLibraryJars(structure, cache).all { Files.isRegularFile(it) && Files.isReadable(it) })
        ManagedImportReuse.CURRENT
    else ManagedImportReuse.CACHED_LIBRARY_UNAVAILABLE

internal enum class GradleLibraryRefresh {
    UNCHANGED,
    REFRESHED,
}

/** A reload can recreate a missing directory at the same path without changing any IntelliJ library URLs. */
internal suspend fun refreshManagedGradleLibraries(
    project: Project,
    root: CanonicalWorkspaceRoot,
): GradleLibraryRefresh {
    if (project.isDisposed || !TrustedProjects.isProjectTrusted(project)) return GradleLibraryRefresh.UNCHANGED
    val imported = managedImport(project, root) as? ManagedImport.Saved ?: return GradleLibraryRefresh.UNCHANGED
    val cache = readAction { gradleUserProperties(project).resolveSibling("caches") }
    return withContext(Dispatchers.IO) { refreshRecreatedJars(gradleLibraryJars(imported.structure, cache)) }
}

internal fun refreshRecreatedJars(jars: Sequence<Path>): GradleLibraryRefresh {
    val local = LocalFileSystem.getInstance()
    val recreated = jars.filter { local.findFileByNioFile(it) == null && Files.isRegularFile(it) }.toList()
    if (recreated.isEmpty()) return GradleLibraryRefresh.UNCHANGED
    local.refreshNioFiles(recreated)
    Logger.getInstance(IdeLifecycleNative::class.java).info("kast_gradle_library_refresh jars=${recreated.size}")
    return GradleLibraryRefresh.REFRESHED
}

internal suspend fun compareGradleSettings(
    project: Project,
    root: CanonicalWorkspaceRoot,
    files: List<Path>,
    userProperties: Path,
    savedChecksums: Map<String, Long>,
): ManagedImportReuse {
    if (userProperties !in files && !Files.notExists(userProperties, NOFOLLOW_LINKS))
        return ManagedImportReuse.USER_PROPERTIES_UNAVAILABLE
    val current = files.mapNotNull { input ->
        if (Files.notExists(input, NOFOLLOW_LINKS)) return@mapNotNull null
        when (val file = gradleSettingsFile(input, root, userProperties)) {
            is Refinement.Refined -> file.value
            is Refinement.Rejected -> return file.failure
        }
    }
    return compareGradleChecksums(project = project, root = root, current = current, savedChecksums = savedChecksums)
}

private suspend fun compareGradleChecksums(
    project: Project,
    root: CanonicalWorkspaceRoot,
    current: List<VirtualFile>,
    savedChecksums: Map<String, Long>,
): ManagedImportReuse = readAction {
    if (current.any { !it.isValid }) return@readAction ManagedImportReuse.INPUTS_UNAVAILABLE
    val gradle = IntellijWorkspaceRefreshPort.GRADLE
    val checksums = current.associate { it.path to it.calculateCrc(project, gradle) }
    // IntelliJ omits zero checksums, including failed reads. An external file requires positive tracker evidence.
    if (checksums.any { (path, crc) -> crc == 0L && !path.isWithin(root) })
        return@readAction ManagedImportReuse.USER_PROPERTIES_UNAVAILABLE
    if (savedChecksums == checksums.filterValues { it != 0L }) ManagedImportReuse.CURRENT
    else ManagedImportReuse.INPUTS_CHANGED
}

/** The lifecycle refresh covers the workspace. Only Gradle's configured user properties can be checked outside it. */
private fun gradleSettingsFile(
    input: Path,
    root: CanonicalWorkspaceRoot,
    userProperties: Path,
): Refinement<VirtualFile, ManagedImportReuse> {
    val unavailable = Refinement.Rejected(ManagedImportReuse.INPUTS_UNAVAILABLE)
    if (!input.isAbsolute || input != input.normalize()) return unavailable
    if (!input.toString().isWithin(root)) {
        return if (input == userProperties) refreshUserProperties(input) else unavailable
    }
    val file = LocalFileSystem.getInstance().findFileByNioFile(input) ?: return unavailable
    return Refinement.Refined(file)
}

private fun refreshUserProperties(path: Path): Refinement<VirtualFile, ManagedImportReuse> {
    val unavailable = Refinement.Rejected(ManagedImportReuse.USER_PROPERTIES_UNAVAILABLE)
    return try {
        if (!Files.isRegularFile(path, NOFOLLOW_LINKS) || !Files.isReadable(path) || path.toRealPath() != path)
            return unavailable
        if (Files.size(path) > FileSizeLimit.getContentLoadLimit(path.extension)) return unavailable
        IntellijWorkspaceRefreshPort.refreshGradleUserProperties(path)
    } catch (_: IOException) {
        unavailable
    }
}

/** The second comparison needs the same refreshed files and project trust as the first. */
internal fun managedInputRecheck(
    project: Project,
    root: CanonicalWorkspaceRoot,
    endpoint: HostedEndpointService,
    operation: NativeWorkspacePreparation,
): ManagedInputRecheck = ManagedInputRecheck {
    val failure = lifecycleVfsFailure(endpoint, operation)
    when {
        failure != null -> Refinement.Rejected(failure)
        project.isDisposed -> Refinement.Rejected(IdeLifecycleFailure.DISPOSED)
        !TrustedProjects.isProjectTrusted(project) -> Refinement.Rejected(IdeLifecycleFailure.TRUST_REQUIRED)
        else -> Refinement.Refined(admitManagedImportReuse(project, root, endpoint))
    }
}

/** A current imported model also settles the Gradle input changes observed before its checksums were read. */
internal suspend fun admitManagedImportReuse(
    project: Project,
    root: CanonicalWorkspaceRoot,
    endpoint: HostedEndpointService,
): ManagedImportReuse {
    val comparison = endpoint.lifecycleModelInputComparison()
    val reuse = managedGradleImportReuse(project, root)
    Logger.getInstance(IdeLifecycleNative::class.java).info("kast_managed_import_reuse outcome=$reuse")
    if (reuse == ManagedImportReuse.CURRENT && comparison is Refinement.Refined) comparison.value.matched()
    return reuse
}

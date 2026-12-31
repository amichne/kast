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
import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironment
import io.github.amichne.kast.distribution.contract.gradle.SavedGradleImport
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.runtime.hosted.HostedEndpointService
import io.github.amichne.kast.runtime.hosted.isWithin
import io.github.amichne.kast.runtime.hosted.workspace.ImportedBuildLogic
import io.github.amichne.kast.runtime.hosted.workspace.ImportedRootBuild
import io.github.amichne.kast.runtime.hosted.workspace.IntellijWorkspaceRefreshPort
import io.github.amichne.kast.runtime.hosted.workspace.MANAGED_GRADLE_IMPORT_ARGUMENTS
import io.github.amichne.kast.runtime.hosted.workspace.MANAGED_GRADLE_IMPORT_REVISION
import io.github.amichne.kast.runtime.hosted.workspace.importedRootBuild
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * What a saved imported model depends on beyond its build files. A Kast upgrade keeps the model only when its import
 * revision, Gradle arguments and Gradle JVM are unchanged; the store also requires the same IDE build.
 */
@Serializable
private data class ManagedImportIdentity(
    val root: String,
    val timestamp: Long,
    val environment: String,
    val revision: Int,
    val arguments: String,
    val gradleJavaHome: String,
)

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
            revision = MANAGED_GRADLE_IMPORT_REVISION,
            arguments = MANAGED_GRADLE_IMPORT_ARGUMENTS,
            gradleJavaHome = host.environment.gradleJavaHome.toString(),
        ),
        structure,
    )
}

internal fun recordManagedGradleImport(
    project: Project,
    root: CanonicalWorkspaceRoot,
    before: BuildLogicBeforeImport,
): ImportedBuildLogicEvidence {
    // The import replaced any moved model, so the donor's checksums no longer describe the saved one.
    RelocatedGradleModels.replaced(root)
    val import = managedImport(project, root) as? ManagedImport.Saved ?: return ImportedBuildLogicEvidence.UNKNOWN
    val logic = ImportedBuildLogic.of(import.structure, root, gradleHome(project))
    // The identity comes last: with it, an earlier digest would describe the new model.
    return recordImportedBuildLogic(project, logic, before).also {
        PropertiesComponent.getInstance(project)
            .setValue(SavedGradleImport.IDENTITY, Json.encodeToString(import.identity))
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
    GRADLE_HOME_FILE_UNAVAILABLE,
    DIRTY,
    INPUTS_CHANGED,

    /** The build logic differs from what the import read, or what it read is unknown. */
    BUILD_LOGIC_CHANGED,
    CACHED_LIBRARY_UNAVAILABLE,

    /**
     * A module's SDK was missing from this profile and could not be restored from verified Gradle data. The import must
     * bind it again.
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
internal suspend fun managedGradleImportReuse(
    project: Project,
    root: CanonicalWorkspaceRoot,
    gradleHome: GradleHomeFiles,
): ManagedImportReuse {
    val imported =
        when (val import = managedImport(project, root)) {
            ManagedImport.Absent -> return ManagedImportReuse.NO_IMPORTED_MODEL
            ManagedImport.RootBuildMissing -> return ManagedImportReuse.ROOT_BUILD_MISSING
            is ManagedImport.Saved -> import
        }
    val recorded = PropertiesComponent.getInstance(project).getValue(SavedGradleImport.IDENTITY)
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
    val inputs =
        compareGradleInputs(
            project = project,
            root = root,
            gradleHome = gradleHome,
            savedChecksums = checksums.checksums,
            structure = imported.structure,
        )
    if (inputs != ManagedImportReuse.CURRENT) return inputs
    val jdk = moduleJdkReuse(project, root)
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

private suspend fun compareGradleInputs(
    project: Project,
    root: CanonicalWorkspaceRoot,
    gradleHome: GradleHomeFiles,
    savedChecksums: Map<String, Long>,
    structure: DataNode<ProjectData>,
): ManagedImportReuse {
    val gradle = IntellijWorkspaceRefreshPort.GRADLE
    val awareness =
        ExternalSystemApiUtil.getManager(gradle) as? ExternalSystemAutoImportAware
            ?: return ManagedImportReuse.INPUTS_UNAVAILABLE
    val files = readAction { awareness.getAffectedExternalProjectFilePaths(root.value, project) }
    val settings =
        compareGradleSettings(
            project = project,
            root = root,
            files = files,
            gradleHome = gradleHome,
            savedChecksums = savedChecksums,
        )
    if (settings != ManagedImportReuse.CURRENT) return settings
    return withContext(Dispatchers.IO) {
        val logic = buildLogicReuse(project, ImportedBuildLogic.of(structure, root, gradleHome.home))
        if (logic != ManagedImportReuse.CURRENT) return@withContext logic
        importedLibraryReuse(structure, ImportedLibraryPlaces.of(root, gradleHome.home))
    }
}

/** Where an import puts the binary files of the libraries that its model names. */
internal class ImportedLibraryPlaces(private val cache: Path, private val checkout: Path) {
    /**
     * Gradle resolves each JAR and klib into [cache]. The Kotlin plugin also extracts the common source sets of a
     * multiplatform library into klibs below [checkout], so a model that came from another checkout names files that
     * only an import writes. A JAR below [checkout] is a project output, which an import does not write.
     */
    fun libraries(structure: DataNode<ProjectData>): Sequence<Path> =
        ExternalSystemApiUtil.findAllRecursively(structure, ProjectKeys.LIBRARY_DEPENDENCY)
            .asSequence()
            .flatMap { it.data.target.getPaths(LibraryPathType.BINARY) }
            .distinct()
            .filter { it.endsWith(JAR, ignoreCase = true) || it.endsWith(KLIB, ignoreCase = true) }
            .map { cache.fileSystem.getPath(it).normalize() }
            .filter { it.startsWith(cache) || (it.startsWith(checkout) && it.toString().endsWith(KLIB, true)) }

    companion object {
        private const val JAR = ".jar"
        private const val KLIB = ".klib"

        fun of(root: CanonicalWorkspaceRoot, gradleHome: Path) =
            ImportedLibraryPlaces(
                cache = gradleHome.resolve("caches"),
                checkout = gradleHome.fileSystem.getPath(root.value),
            )
    }
}

/** An import can recreate each of these files. The settings tracker does not watch them. */
internal fun importedLibraryReuse(
    structure: DataNode<ProjectData>,
    places: ImportedLibraryPlaces,
): ManagedImportReuse =
    if (places.libraries(structure).all { Files.isRegularFile(it) && Files.isReadable(it) }) ManagedImportReuse.CURRENT
    else ManagedImportReuse.CACHED_LIBRARY_UNAVAILABLE

/** A reload can recreate a missing directory at the same path without changing any IntelliJ library URLs. */
internal suspend fun refreshManagedGradleLibraries(
    project: Project,
    root: CanonicalWorkspaceRoot,
): GradleLibraryRefresh {
    if (project.isDisposed || !TrustedProjects.isProjectTrusted(project)) return GradleLibraryRefresh.UNCHANGED
    val imported = managedImport(project, root) as? ManagedImport.Saved ?: return GradleLibraryRefresh.UNCHANGED
    val places = ImportedLibraryPlaces.of(root, readAction { gradleHome(project) })
    return withContext(Dispatchers.IO) { refreshRecreatedLibraries(places.libraries(imported.structure)) }
}

internal suspend fun compareGradleSettings(
    project: Project,
    root: CanonicalWorkspaceRoot,
    files: List<Path>,
    gradleHome: GradleHomeFiles,
    savedChecksums: Map<String, Long>,
): ManagedImportReuse {
    val current =
        when (val known = gradleHome.known(files)) {
            is Refinement.Refined -> known.value.toMutableList()
            is Refinement.Rejected -> return known.failure
        }
    val compared = gradleHome.files.map { it.path }.toSet()
    for (input in files.filterNot { it in compared || Files.notExists(it, NOFOLLOW_LINKS) }) {
        when (val file = gradleSettingsFile(input, root)) {
            is Refinement.Refined -> current += file.value
            is Refinement.Rejected -> return file.failure
        }
    }
    return compareGradleChecksums(project = project, root = root, current = current, savedChecksums = savedChecksums)
}

/** The existing files of the home, if [listed] names each of them. */
private fun GradleHomeFiles.known(listed: List<Path>): Refinement<List<VirtualFile>, ManagedImportReuse> {
    val unavailable = Refinement.Rejected(ManagedImportReuse.GRADLE_HOME_FILE_UNAVAILABLE)
    val known = mutableListOf<VirtualFile>()
    for (file in files) {
        when (file) {
            // The file can appear after its refresh, and then nothing has compared its content.
            is GradleHomeFile.Absent ->
                if (Files.exists(file.path, NOFOLLOW_LINKS))
                    return Refinement.Rejected(ManagedImportReuse.INPUTS_CHANGED)
            is GradleHomeFile.Known -> if (file.path in listed) known += file.file else return unavailable
            is GradleHomeFile.Unavailable -> return unavailable
        }
    }
    return Refinement.Refined(known)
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
        return@readAction ManagedImportReuse.GRADLE_HOME_FILE_UNAVAILABLE
    if (savedChecksums == checksums.filterValues { it != 0L }) ManagedImportReuse.CURRENT
    else ManagedImportReuse.INPUTS_CHANGED
}

/** The lifecycle refresh covers the workspace. Outside it, only the files in the Gradle home can be checked. */
private fun gradleSettingsFile(
    input: Path,
    root: CanonicalWorkspaceRoot,
): Refinement<VirtualFile, ManagedImportReuse> {
    val unavailable = Refinement.Rejected(ManagedImportReuse.INPUTS_UNAVAILABLE)
    if (!input.isAbsolute || input != input.normalize() || !input.toString().isWithin(root)) return unavailable
    val file = LocalFileSystem.getInstance().findFileByNioFile(input) ?: return unavailable
    return Refinement.Refined(file)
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
    val gradleHome = GradleHomeFiles.refreshed(readAction { gradleHome(project) })
    withContext(Dispatchers.IO) { watchBuildLogic(project, root, gradleHome.home) }
    // A change from here on stays pending, so no file may be listed or read for the comparison before this line.
    val comparison = endpoint.lifecycleModelInputComparison()
    val reuse = managedGradleImportReuse(project, root, gradleHome)
    Logger.getInstance(IdeLifecycleNative::class.java).info("kast_managed_import_reuse outcome=$reuse")
    if (reuse == ManagedImportReuse.CURRENT && comparison is Refinement.Refined) comparison.value.matched()
    return reuse
}

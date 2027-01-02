package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import java.util.UUID
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What index bytes are valid for: one IDE distribution. Kast's own build does not change that storage. */
@Serializable
internal data class IndexStorage(
    val platform: ContainerPlatform,
    val platformBuild: String,
    val distributionSha256: String,
) {
    companion object {
        fun of(runtime: AdmittedContainerRuntime) =
            IndexStorage(runtime.manifest.platform, runtime.manifest.platformBuild, runtime.manifest.distributionSha256)
    }
}

/**
 * Index storage records absolute paths. Besides the workspace itself, the store root holds the shared JDKs and the
 * Gradle home holds the dependency libraries, so reuse needs both at the same paths.
 */
internal data class IndexTarget(val storage: IndexStorage, val storeRoot: Path, val gradleHome: Path) {
    /**
     * A private Gradle home is in the directory of its workspace. A restore there would prevent the creation of the
     * workspace, and a replacement would remove the Gradle files with the workspace.
     */
    val gradleHomeIsPrivate: Boolean
        get() = gradleHome.startsWith(workspacesOf(storeRoot))
}

/** A fact that differs between an artifact and this machine. Each keeps both values. */
@Serializable
internal sealed interface IndexMismatch {
    @Serializable
    @SerialName("STORAGE")
    data class Storage(val artifact: IndexStorage, val local: IndexStorage) : IndexMismatch

    @Serializable
    @SerialName("STORE_ROOT")
    data class StoreRoot(val artifact: String, val local: String) : IndexMismatch

    @Serializable
    @SerialName("GRADLE_HOME")
    data class GradleHome(val artifact: String, val local: String) : IndexMismatch
}

internal sealed interface IndexImportDecision {
    /** [key] names the seed snapshot that the artifact replaces. */
    data class Accepted(val key: String) : IndexImportDecision

    data class Rejected(val mismatches: List<IndexMismatch>) : IndexImportDecision
}

internal fun decideIndexImport(artifact: IndexTarget, local: IndexTarget): IndexImportDecision {
    val mismatches = buildList {
        if (artifact.storage != local.storage) add(IndexMismatch.Storage(artifact.storage, local.storage))
        if (artifact.storeRoot != local.storeRoot)
            add(IndexMismatch.StoreRoot(artifact.storeRoot.toString(), local.storeRoot.toString()))
        if (artifact.gradleHome != local.gradleHome)
            add(IndexMismatch.GradleHome(artifact.gradleHome.toString(), local.gradleHome.toString()))
    }
    return if (mismatches.isEmpty())
        IndexImportDecision.Accepted(WorkspaceSeedSnapshots.snapshotKey(local.storage, local.gradleHome))
    else IndexImportDecision.Rejected(mismatches)
}

/** The wire form of `kast-index.json`. [admitIndexManifest] refines it before any use. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class WorkspaceIndexManifest(
    val storage: IndexStorage,
    val storeRoot: String,
    val gradleHome: String,
    val donor: String,
    val hostLifetime: String,
    @Required val kind: String = KIND,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val project: IndexProject? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val buildInputs: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val model: ArchivedModel? = null,
    @Required val schemaVersion: Int = version(project, buildInputs, model),
) {
    companion object {
        const val KIND = "KAST_WORKSPACE_INDEX"
        const val SCHEMA_VERSION = 1
        const val PREPARED_VERSION = 2
        const val RELOCATABLE_VERSION = 3

        /** The Host compares the checkout with the one of the import before it uses the model. */
        const val COMPARED_VERSION = 4
        const val ENTRY = "kast-index.json"

        fun version(project: IndexProject?, buildInputs: String?, model: ArchivedModel?): Int =
            when {
                project == null -> SCHEMA_VERSION
                buildInputs == null -> PREPARED_VERSION
                model == null -> RELOCATABLE_VERSION
                else -> COMPARED_VERSION
            }
    }
}

internal class AdmittedIndexManifest(
    val target: IndexTarget,
    val source: WorkspaceSeedSnapshotRecord,
    val layout: IndexProjectLayout?,
    val model: IndexModel,
)

internal fun admitIndexManifest(
    manifest: WorkspaceIndexManifest
): Refinement<AdmittedIndexManifest, IndexArtifactDefect> {
    val storeRoot = absoluteNormalPath(manifest.storeRoot)
    val gradleHome = absoluteNormalPath(manifest.gradleHome)
    if (storeRoot !is Refinement.Refined || gradleHome !is Refinement.Refined)
        return Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
    val layout =
        when (val admitted = manifest.projectLayout()) {
            is Refinement.Rejected -> return admitted
            is Refinement.Refined -> admitted.value
        }
    val valid =
        manifest.kind == WorkspaceIndexManifest.KIND &&
            runtimeDigest.matches(manifest.storage.distributionSha256) &&
            manifest.storage.platformBuild.isNotBlank() &&
            ContainerId.parse(manifest.donor) is Refinement.Refined &&
            canonicalUuid(manifest.hostLifetime)
    return if (!valid) Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
    else
        Refinement.Refined(
            AdmittedIndexManifest(
                target = IndexTarget(manifest.storage, storeRoot.value, gradleHome.value),
                source =
                    WorkspaceSeedSnapshotRecord(
                        manifest.donor,
                        manifest.hostLifetime,
                        manifest.project,
                        buildInputs = manifest.buildInputs,
                    ),
                layout = layout,
                model = manifest.indexModel(),
            )
        )
}

/** A digest of the build files belongs to a model, and so does the record of its checkout, which needs both. */
private fun WorkspaceIndexManifest.evidenceIsWhole(): Boolean =
    if (buildInputs == null) model == null else project != null && runtimeDigest.matches(buildInputs)

private fun WorkspaceIndexManifest.projectLayout(): Refinement<IndexProjectLayout?, IndexArtifactDefect> {
    val invalid = Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
    if (schemaVersion != WorkspaceIndexManifest.version(project, buildInputs, model) || !evidenceIsWhole())
        return invalid
    if (project == null) return Refinement.Refined(null)
    if (!runtimeDigest.matches(project.sha256)) return invalid
    val root = absoluteNormalPath(project.root)
    if (root !is Refinement.Refined || root.value.parent == null || root.value.toString() != project.root)
        return invalid
    if (ContainerId.forWorkspace(root.value).text != donor) return invalid
    return Refinement.Refined(IndexProjectLayout(root.value))
}

/** Why an artifact's bytes cannot be installed. */
@Serializable
internal enum class IndexArtifactDefect {
    /** The file is not a readable ZIP stream. */
    UNREADABLE,

    /** The first entry is not `kast-index.json`. */
    MANIFEST_MISSING,
    MANIFEST_INVALID,

    /** An entry is outside the declared storage, names a parent, or repeats. */
    ENTRY_REJECTED,

    /** The index pair is incomplete or the declared project files failed validation. */
    STORAGE_INCOMPLETE,
    CAPACITY_EXCEEDED,

    /** The Gradle library stamp table repeats, is too large, or does not decode. */
    LIBRARY_STAMPS_INVALID,
}

@Serializable
internal sealed interface IndexExportFailure {
    /** The workspace's generation or request lease was not admitted. */
    @Serializable @SerialName("WORKSPACE") data class Workspace(val failure: ContainerFailure) : IndexExportFailure

    @Serializable @SerialName("RETIREMENT") data class Retirement(val failure: ContainerFailure) : IndexExportFailure

    /** The last Host did not save a SMART index under this runtime, or its storage is not admitted. */
    @Serializable @SerialName("NOT_SETTLED") data class NotSettled(val failure: ContainerFailure) : IndexExportFailure

    /** The IDE still holds its configuration lock, so its storage may be unflushed. */
    @Serializable @SerialName("HOST_RUNNING") data object HostRunning : IndexExportFailure

    @Serializable @SerialName("RECORDS_UNAVAILABLE") data object RecordsUnavailable : IndexExportFailure

    @Serializable @SerialName("UNWRITABLE") data object Unwritable : IndexExportFailure
}

@Serializable
internal sealed interface WorkspaceIndexExport {
    @Serializable
    @SerialName("EXPORTED")
    data class Exported(val manifest: WorkspaceIndexManifest, val artifact: String) : WorkspaceIndexExport

    @Serializable @SerialName("REJECTED") data class Rejected(val failure: IndexExportFailure) : WorkspaceIndexExport
}

/**
 * Stops the workspace Host through [retire] under an exclusive request lease, then writes its settled index storage to
 * [output]. The lease keeps any request from starting the Host again until the artifact is complete.
 */
internal fun exportWorkspaceIndex(
    store: ContainerStore,
    owned: AdmittedWorkspace,
    output: Path,
    terms: IndexExportTerms = IndexExportTerms(),
    retire: (AdmittedContainer) -> Refinement<Unit, ContainerFailure>,
): WorkspaceIndexExport {
    val container =
        when (val generation = containerFiles { store.admitGeneration(owned) }) {
            is Refinement.Rejected ->
                return WorkspaceIndexExport.Rejected(IndexExportFailure.Workspace(generation.failure))
            is Refinement.Refined -> generation.value
        }
    val leased = containerFiles {
        ContainerQueryLease.whileIdle(container) {
            Refinement.Refined(exportStopped(store, container, output, terms, retire))
        }
    }
    return when (leased) {
        is Refinement.Rejected -> WorkspaceIndexExport.Rejected(IndexExportFailure.Workspace(leased.failure))
        is Refinement.Refined -> leased.value
    }
}

private fun exportStopped(
    store: ContainerStore,
    container: AdmittedContainer,
    output: Path,
    terms: IndexExportTerms,
    retire: (AdmittedContainer) -> Refinement<Unit, ContainerFailure>,
): WorkspaceIndexExport {
    val retired =
        when (val stopped = retire(container)) {
            is Refinement.Rejected -> stopped
            is Refinement.Refined -> store.recordRetirement(container)
        }
    when (retired) {
        is Refinement.Rejected -> return WorkspaceIndexExport.Rejected(IndexExportFailure.Retirement(retired.failure))
        is Refinement.Refined -> Unit
    }
    val settled = containerFiles {
        when (val admitted = admitSettledIndex(container)) {
            is Refinement.Rejected -> admitted
            is Refinement.Refined -> readContainerRecord<HostExitRecord>(HostExitRecord.path(container.state))
        }
    }
    val exit =
        when (settled) {
            is Refinement.Rejected ->
                return WorkspaceIndexExport.Rejected(IndexExportFailure.NotSettled(settled.failure))
            is Refinement.Refined -> settled.value
        }
    if (!ideStopped(container)) return WorkspaceIndexExport.Rejected(IndexExportFailure.HostRunning)
    return exportStorage(store, container, output, terms, exit)
}

private fun exportStorage(
    store: ContainerStore,
    container: AdmittedContainer,
    output: Path,
    terms: IndexExportTerms,
    exit: HostExitRecord,
): WorkspaceIndexExport {
    val system = container.state.resolve("system")
    val files =
        when (val selected = containerFiles { workspaceSeedFiles(system, WorkspaceSeedScope.INDEX) }) {
            is Refinement.Rejected ->
                return WorkspaceIndexExport.Rejected(IndexExportFailure.NotSettled(selected.failure))
            is Refinement.Refined -> selected.value
        }
    val project =
        when (terms.scope) {
            WorkspaceSeedScope.INDEX -> null
            WorkspaceSeedScope.WORKSPACE -> IndexProjectLayout(container.workspace).select(system, ModelUse.ARCHIVE)
        }
    if (files.size + (project?.names?.size ?: 0) > MAXIMUM_PROFILE_FILES)
        return WorkspaceIndexExport.Rejected(IndexExportFailure.NotSettled(ContainerFailure.CAPACITY_EXCEEDED))
    val buildInputs = project?.let { buildInputDigest(container.workspace) }
    val manifest =
        WorkspaceIndexManifest(
            storage = IndexStorage.of(container.runtime),
            storeRoot = store.root.toString(),
            gradleHome = container.gradleHome.toString(),
            donor = container.id.text,
            hostLifetime = exit.hostLifetime,
            project = project?.project,
            buildInputs = buildInputs?.hex,
            model = buildInputs?.let { project.checkout?.archivedModel() },
        )
    return when (
        writeIndexArtifact(
            manifest = manifest,
            container = container,
            content = IndexArtifactContent(files, project, terms.times),
            output = output,
        )
    ) {
        IndexArtifactWrite.WRITTEN -> WorkspaceIndexExport.Exported(manifest, output.toString())
        IndexArtifactWrite.RECORDS_UNAVAILABLE -> WorkspaceIndexExport.Rejected(IndexExportFailure.RecordsUnavailable)
        IndexArtifactWrite.UNWRITABLE -> WorkspaceIndexExport.Rejected(IndexExportFailure.Unwritable)
    }
}

internal fun absoluteNormalPath(text: String): Refinement<Path, IndexArtifactDefect> =
    try {
        val path = Path.of(text)
        if (path.isAbsolute && path.normalize() == path) Refinement.Refined(path)
        else Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
    } catch (_: java.nio.file.InvalidPathException) {
        Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
    }

private fun canonicalUuid(text: String): Boolean =
    try {
        UUID.fromString(text).toString() == text
    } catch (_: IllegalArgumentException) {
        false
    }

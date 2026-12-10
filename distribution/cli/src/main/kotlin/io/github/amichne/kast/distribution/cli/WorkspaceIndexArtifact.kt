package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.kernel.Refinement
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString

/*
 * A portable workspace index artifact is one ZIP file: `kast-index.json` first, then the index storage
 * (`system/caches/` and `system/index/`) of one settled Host. Importing it installs the seed snapshot that a new
 * workspace with the same IDE distribution, store, and Gradle home seeds from. It never creates a workspace or grants
 * trust. Project storage names one workspace and stays out of the artifact.
 */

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
internal data class IndexTarget(val storage: IndexStorage, val storeRoot: Path, val gradleHome: Path)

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
@Serializable
internal data class WorkspaceIndexManifest(
    val storage: IndexStorage,
    val storeRoot: String,
    val gradleHome: String,
    val donor: String,
    val hostLifetime: String,
    @Required val kind: String = KIND,
    @Required val schemaVersion: Int = SCHEMA_VERSION,
) {
    companion object {
        const val KIND = "KAST_WORKSPACE_INDEX"
        const val SCHEMA_VERSION = 1
        const val ENTRY = "kast-index.json"
    }
}

internal class AdmittedIndexManifest(val target: IndexTarget, val source: WorkspaceSeedSnapshotRecord)

internal fun admitIndexManifest(manifest: WorkspaceIndexManifest): Refinement<AdmittedIndexManifest, IndexArtifactDefect> {
    val storeRoot = absoluteNormalPath(manifest.storeRoot)
    val gradleHome = absoluteNormalPath(manifest.gradleHome)
    if (storeRoot !is Refinement.Refined || gradleHome !is Refinement.Refined)
        return Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
    val valid =
        manifest.kind == WorkspaceIndexManifest.KIND &&
            manifest.schemaVersion == WorkspaceIndexManifest.SCHEMA_VERSION &&
            runtimeDigest.matches(manifest.storage.distributionSha256) &&
            manifest.storage.platformBuild.isNotBlank() &&
            ContainerId.parse(manifest.donor) is Refinement.Refined &&
            canonicalUuid(manifest.hostLifetime)
    return if (!valid) Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
    else
        Refinement.Refined(
            AdmittedIndexManifest(
                IndexTarget(manifest.storage, storeRoot.value, gradleHome.value),
                WorkspaceSeedSnapshotRecord(manifest.donor, manifest.hostLifetime),
            )
        )
}

/** Why an artifact's bytes cannot be installed. */
@Serializable
internal enum class IndexArtifactDefect {
    /** The file is not a readable ZIP stream. */
    UNREADABLE,

    /** The first entry is not `kast-index.json`. */
    MANIFEST_MISSING,

    MANIFEST_INVALID,

    /** An entry is outside `system/caches` and `system/index`, names a parent, or repeats. */
    ENTRY_REJECTED,

    /** `system/caches` or `system/index` is absent; they are valid only together. */
    STORAGE_INCOMPLETE,

    CAPACITY_EXCEEDED,
}

@Serializable
internal sealed interface IndexExportFailure {
    /** The workspace's generation or request lease was not admitted. */
    @Serializable
    @SerialName("WORKSPACE")
    data class Workspace(val failure: ContainerFailure) : IndexExportFailure

    @Serializable
    @SerialName("RETIREMENT")
    data class Retirement(val failure: ContainerFailure) : IndexExportFailure

    /** The last Host did not save a SMART index under this runtime, or its storage is not admitted. */
    @Serializable
    @SerialName("NOT_SETTLED")
    data class NotSettled(val failure: ContainerFailure) : IndexExportFailure

    /** The IDE still holds its configuration lock, so its storage may be unflushed. */
    @Serializable @SerialName("HOST_RUNNING") data object HostRunning : IndexExportFailure

    @Serializable @SerialName("UNWRITABLE") data object Unwritable : IndexExportFailure
}

@Serializable
internal sealed interface WorkspaceIndexExport {
    @Serializable
    @SerialName("EXPORTED")
    data class Exported(val manifest: WorkspaceIndexManifest, val artifact: String) : WorkspaceIndexExport

    @Serializable
    @SerialName("REJECTED")
    data class Rejected(val failure: IndexExportFailure) : WorkspaceIndexExport
}

@Serializable
internal sealed interface WorkspaceIndexImport {
    /** New workspaces with the artifact's Gradle home seed from it; [donor] names the exporting container. */
    @Serializable @SerialName("INSTALLED") data class Installed(val donor: String) : WorkspaceIndexImport

    @Serializable
    @SerialName("MISMATCHED")
    data class Mismatched(val mismatches: List<IndexMismatch>) : WorkspaceIndexImport

    /** A capture or a seed held the snapshot; nothing was written. */
    @Serializable @SerialName("BUSY") data object Busy : WorkspaceIndexImport

    @Serializable
    @SerialName("DEFECTIVE")
    data class Defective(val defect: IndexArtifactDefect) : WorkspaceIndexImport

    @Serializable
    @SerialName("STORE_REJECTED")
    data class StoreRejected(val failure: ContainerFailure) : WorkspaceIndexImport
}

/**
 * Stops the workspace Host through [retire] under an exclusive request lease, then writes its settled index storage to
 * [output]. The lease keeps any request from starting the Host again until the artifact is complete.
 */
internal fun exportWorkspaceIndex(
    store: ContainerStore,
    owned: AdmittedWorkspace,
    output: Path,
    retire: (AdmittedContainer) -> Refinement<Unit, ContainerFailure>,
): WorkspaceIndexExport {
    val container =
        when (val generation = containerFiles { store.admitGeneration(owned) }) {
            is Refinement.Rejected -> return WorkspaceIndexExport.Rejected(IndexExportFailure.Workspace(generation.failure))
            is Refinement.Refined -> generation.value
        }
    val leased = containerFiles {
        ContainerQueryLease.whileIdle(container) { Refinement.Refined(exportStopped(store, container, output, retire)) }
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
            is Refinement.Rejected -> return WorkspaceIndexExport.Rejected(IndexExportFailure.NotSettled(settled.failure))
            is Refinement.Refined -> settled.value
        }
    if (!ideStopped(container)) return WorkspaceIndexExport.Rejected(IndexExportFailure.HostRunning)
    val system = container.state.resolve("system")
    val files =
        when (val selected = containerFiles { workspaceSeedFiles(system, WorkspaceSeedScope.INDEX) }) {
            is Refinement.Rejected -> return WorkspaceIndexExport.Rejected(IndexExportFailure.NotSettled(selected.failure))
            is Refinement.Refined -> selected.value
        }
    val manifest =
        WorkspaceIndexManifest(
            IndexStorage.of(container.runtime),
            store.root.toString(),
            container.gradleHome.toString(),
            container.id.text,
            exit.hostLifetime,
        )
    return when (writeIndexArtifact(manifest, system, files, output)) {
        IndexArtifactWrite.WRITTEN -> WorkspaceIndexExport.Exported(manifest, output.toString())
        IndexArtifactWrite.UNWRITABLE -> WorkspaceIndexExport.Rejected(IndexExportFailure.Unwritable)
    }
}

private enum class IndexArtifactWrite {
    WRITTEN,
    UNWRITABLE,
}

/** Writes beside [output] and renames, so [output] is either absent, the previous file, or a complete artifact. */
private fun writeIndexArtifact(
    manifest: WorkspaceIndexManifest,
    system: Path,
    files: List<Path>,
    output: Path,
): IndexArtifactWrite {
    val partial = output.resolveSibling(".${output.fileName}.${UUID.randomUUID()}.partial")
    return try {
        ZipOutputStream(BufferedOutputStream(Files.newOutputStream(partial, StandardOpenOption.CREATE_NEW))).use { zip
            ->
            zip.putNextEntry(ZipEntry(WorkspaceIndexManifest.ENTRY))
            zip.write(containerJson.encodeToString(manifest).toByteArray())
            zip.closeEntry()
            for (path in files) {
                val name = "system/" + system.relativize(path).joinToString("/")
                if (Files.isDirectory(path, NOFOLLOW_LINKS)) {
                    zip.putNextEntry(ZipEntry("$name/"))
                } else {
                    zip.putNextEntry(ZipEntry(name))
                    Files.copy(path, zip)
                }
                zip.closeEntry()
            }
        }
        Files.move(partial, output, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        IndexArtifactWrite.WRITTEN
    } catch (_: IOException) {
        Files.deleteIfExists(partial)
        IndexArtifactWrite.UNWRITABLE
    }
}

/**
 * Installs [input] as the seed snapshot for [runtime] and [gradleHome] in [store]. Every fact that differs from this
 * machine rejects before the store is touched, and a defective entry discards everything written.
 */
internal fun importWorkspaceIndex(
    store: ContainerStore,
    runtime: AdmittedContainerRuntime,
    gradleHome: Path,
    input: Path,
): WorkspaceIndexImport {
    val stream =
        try {
            ZipInputStream(BufferedInputStream(Files.newInputStream(input)))
        } catch (_: IOException) {
            return WorkspaceIndexImport.Defective(IndexArtifactDefect.UNREADABLE)
        }
    return stream.use { zip ->
        val manifest =
            when (val read = readIndexManifest(zip)) {
                is Refinement.Rejected -> return@use WorkspaceIndexImport.Defective(read.failure)
                is Refinement.Refined -> read.value
            }
        val local = IndexTarget(IndexStorage.of(runtime), store.root, gradleHome)
        when (val decision = decideIndexImport(manifest.target, local)) {
            is IndexImportDecision.Rejected -> WorkspaceIndexImport.Mismatched(decision.mismatches)
            is IndexImportDecision.Accepted ->
                when (
                    val installed =
                        WorkspaceSeedSnapshots(store).install(decision.key, manifest.source) { system ->
                            extractIndexStorage(zip, system)
                        }
                ) {
                    WorkspaceSeedSnapshotInstall.Installed -> WorkspaceIndexImport.Installed(manifest.source.donor)
                    WorkspaceSeedSnapshotInstall.Busy -> WorkspaceIndexImport.Busy
                    is WorkspaceSeedSnapshotInstall.StoreRejected -> WorkspaceIndexImport.StoreRejected(installed.failure)
                    is WorkspaceSeedSnapshotInstall.FillRejected ->
                        when (val failure = installed.failure) {
                            is IndexExtraction.Defect -> WorkspaceIndexImport.Defective(failure.defect)
                            is IndexExtraction.Store -> WorkspaceIndexImport.StoreRejected(failure.failure)
                        }
                }
        }
    }
}

/** Reading the artifact and writing the store fail for different reasons, so they stay apart. */
private sealed interface IndexExtraction {
    data class Defect(val defect: IndexArtifactDefect) : IndexExtraction

    data class Store(val failure: ContainerFailure) : IndexExtraction
}

private sealed interface ArtifactEntry {
    data class Next(val entry: ZipEntry) : ArtifactEntry

    data object End : ArtifactEntry
}

private fun nextEntry(zip: ZipInputStream): Refinement<ArtifactEntry, IndexArtifactDefect> =
    try {
        Refinement.Refined(zip.nextEntry?.let(ArtifactEntry::Next) ?: ArtifactEntry.End)
    } catch (_: IOException) {
        Refinement.Rejected(IndexArtifactDefect.UNREADABLE)
    }

private fun readIndexManifest(zip: ZipInputStream): Refinement<AdmittedIndexManifest, IndexArtifactDefect> {
    val first =
        when (val next = nextEntry(zip)) {
            is Refinement.Rejected -> return next
            is Refinement.Refined -> next.value
        }
    when (first) {
        ArtifactEntry.End -> return Refinement.Rejected(IndexArtifactDefect.MANIFEST_MISSING)
        is ArtifactEntry.Next ->
            if (first.entry.name != WorkspaceIndexManifest.ENTRY)
                return Refinement.Rejected(IndexArtifactDefect.MANIFEST_MISSING)
    }
    val bytes =
        try {
            zip.readNBytes(MAXIMUM_MANIFEST_BYTES + 1)
        } catch (_: IOException) {
            return Refinement.Rejected(IndexArtifactDefect.UNREADABLE)
        }
    if (bytes.size > MAXIMUM_MANIFEST_BYTES) return Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
    val manifest =
        try {
            containerJson.decodeFromString<WorkspaceIndexManifest>(bytes.decodeToString(throwOnInvalidSequence = true))
        } catch (_: SerializationException) {
            return Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
        } catch (_: IllegalArgumentException) {
            return Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
        } catch (_: CharacterCodingException) {
            return Refinement.Rejected(IndexArtifactDefect.MANIFEST_INVALID)
        }
    return admitIndexManifest(manifest)
}

/** Writes each admitted entry beneath the private `system` directory of a staged snapshot. */
private fun extractIndexStorage(zip: ZipInputStream, system: Path): Refinement<Unit, IndexExtraction> {
    val staging = system.parent
    var entries = 0L
    while (true) {
        val entry =
            when (val next = nextEntry(zip)) {
                is Refinement.Rejected -> return Refinement.Rejected(IndexExtraction.Defect(next.failure))
                is Refinement.Refined ->
                    when (val read = next.value) {
                        ArtifactEntry.End -> break
                        is ArtifactEntry.Next -> read.entry
                    }
            }
        if (++entries > MAXIMUM_PROFILE_FILES)
            return Refinement.Rejected(IndexExtraction.Defect(IndexArtifactDefect.CAPACITY_EXCEEDED))
        val admitted =
            when (val path = admitIndexEntry(entry.name)) {
                is Refinement.Rejected -> return Refinement.Rejected(IndexExtraction.Defect(path.failure))
                is Refinement.Refined -> path.value
            }
        val target = admitted.segments.fold(staging, Path::resolve)
        if (Files.exists(target, NOFOLLOW_LINKS) && !(admitted.directory && Files.isDirectory(target, NOFOLLOW_LINKS)))
            return Refinement.Rejected(IndexExtraction.Defect(IndexArtifactDefect.ENTRY_REJECTED))
        when (val written = writeEntry(zip, target, admitted.directory)) {
            is Refinement.Rejected -> return written
            is Refinement.Refined -> Unit
        }
    }
    return if (WORKSPACE_SEED_STORAGE.all { Files.isDirectory(system.resolve(it), NOFOLLOW_LINKS) })
        Refinement.Refined(Unit)
    else Refinement.Rejected(IndexExtraction.Defect(IndexArtifactDefect.STORAGE_INCOMPLETE))
}

private fun writeEntry(zip: ZipInputStream, target: Path, directory: Boolean): Refinement<Unit, IndexExtraction> {
    val created = containerFiles {
        Files.createDirectories(if (directory) target else target.parent, privateDirectory)
        if (!directory) Files.createFile(target, privateFile)
        Refinement.Refined(Unit)
    }
    when (created) {
        is Refinement.Rejected -> return Refinement.Rejected(IndexExtraction.Store(created.failure))
        is Refinement.Refined -> if (directory) return created
    }
    // Store effects fail inside containerFiles; only reading the artifact is caught in the copy itself.
    return when (val copied = containerFiles { Refinement.Refined(copyEntry(zip, target)) }) {
        is Refinement.Rejected -> Refinement.Rejected(IndexExtraction.Store(copied.failure))
        is Refinement.Refined -> copied.value
    }
}

private fun copyEntry(zip: ZipInputStream, target: Path): Refinement<Unit, IndexExtraction> {
    Files.newOutputStream(target, StandardOpenOption.WRITE).use { output ->
        val buffer = ByteArray(COPY_BUFFER_BYTES)
        while (true) {
            val count =
                try {
                    zip.read(buffer)
                } catch (_: IOException) {
                    return Refinement.Rejected(IndexExtraction.Defect(IndexArtifactDefect.UNREADABLE))
                }
            if (count < 0) return Refinement.Refined(Unit)
            output.write(buffer, 0, count)
        }
    }
}

/** One admitted entry path: `system`, a seed storage directory, then plain names. */
internal class IndexEntryPath private constructor(val segments: List<String>, val directory: Boolean) {
    companion object {
        fun admit(name: String): Refinement<IndexEntryPath, IndexArtifactDefect> {
            val directory = name.endsWith("/")
            val segments = name.removeSuffix("/").split('/')
            val valid =
                segments.size >= 2 &&
                    segments[0] == "system" &&
                    segments[1] in WORKSPACE_SEED_STORAGE &&
                    segments.all { it.isNotEmpty() && it != "." && it != ".." && '\\' !in it && '\u0000' !in it }
            return if (valid) Refinement.Refined(IndexEntryPath(segments, directory))
            else Refinement.Rejected(IndexArtifactDefect.ENTRY_REJECTED)
        }
    }
}

private fun admitIndexEntry(name: String) = IndexEntryPath.admit(name)

private fun absoluteNormalPath(text: String): Refinement<Path, IndexArtifactDefect> =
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

private val privateDirectory = PosixFilePermissions.asFileAttribute(containerDirectoryMode)
private val privateFile = PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))
private const val MAXIMUM_MANIFEST_BYTES = 64 * 1024
private const val COPY_BUFFER_BYTES = 64 * 1024

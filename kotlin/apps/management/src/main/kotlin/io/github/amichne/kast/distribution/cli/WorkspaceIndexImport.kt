package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.NoSuchFileException
import java.nio.file.Path
import java.util.zip.ZipInputStream
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

// Import installs one settled Host's index and optional Gradle model as a seed. It never grants workspace trust.

@Serializable
internal sealed interface WorkspaceIndexImport {
    /** New workspaces with the artifact's Gradle home seed from it; [donor] names the exporting container. */
    @Serializable @SerialName("INSTALLED") data class Installed(val donor: String) : WorkspaceIndexImport

    @Serializable
    @SerialName("MISMATCHED")
    data class Mismatched(val mismatches: List<IndexMismatch>) : WorkspaceIndexImport

    /** No file exists at the given path; nothing was written. */
    @Serializable @SerialName("NOT_FOUND") data class NotFound(val input: String) : WorkspaceIndexImport

    /** A capture or a seed held the snapshot; nothing was written. */
    @Serializable @SerialName("BUSY") data object Busy : WorkspaceIndexImport

    /** The caller keeps a saved index, and this machine has one; nothing was written. */
    @Serializable @SerialName("OCCUPIED") data object Occupied : WorkspaceIndexImport

    @Serializable @SerialName("DEFECTIVE") data class Defective(val defect: IndexArtifactDefect) : WorkspaceIndexImport

    @Serializable
    @SerialName("STORE_REJECTED")
    data class StoreRejected(val failure: ContainerFailure) : WorkspaceIndexImport
}

/** What an import may change and how much it may write. A person's own archive has no declared size. */
internal data class IndexImportTerms(
    val existing: ExistingSnapshot = ExistingSnapshot.REPLACE,
    val expandedBytes: Long = Long.MAX_VALUE,
)

/**
 * Installs [input] as the seed snapshot for [runtime] and [gradleHome] in [store]. Every fact that differs from this
 * machine rejects before the store is touched, and a defective entry discards everything written.
 */
internal fun importWorkspaceIndex(
    store: ContainerStore,
    runtime: AdmittedContainerRuntime,
    gradleHome: Path,
    input: Path,
    terms: IndexImportTerms = IndexImportTerms(),
): WorkspaceIndexImport {
    val stream =
        try {
            boundedZip(BufferedInputStream(Files.newInputStream(input)), terms.expandedBytes)
        } catch (_: NoSuchFileException) {
            return WorkspaceIndexImport.NotFound(input.toString())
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
                installIndex(
                    store = store,
                    runtime = runtime,
                    gradleHome = gradleHome,
                    key = decision.key,
                    manifest = manifest,
                    zip = zip,
                    existing = terms.existing,
                )
        }
    }
}

internal fun boundedZip(source: InputStream, expandedBytes: Long): ZipInputStream =
    BoundedZipInputStream(source, expandedBytes)

/**
 * Stops after [remaining] expanded bytes. The local headers that this stream reads can disagree with the archive's
 * directory, so a size that someone else computed is only a claim.
 */
private class BoundedZipInputStream(source: InputStream, private var remaining: Long) : ZipInputStream(source) {
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = super.read(buffer, offset, length)
        if (count > 0) remaining -= count
        if (remaining < 0) throw IOException("The archive holds more bytes than its size says.")
        return count
    }
}

private fun installIndex(
    store: ContainerStore,
    runtime: AdmittedContainerRuntime,
    gradleHome: Path,
    key: String,
    manifest: AdmittedIndexManifest,
    zip: ZipInputStream,
    existing: ExistingSnapshot,
): WorkspaceIndexImport =
    when (
        val installed =
            WorkspaceSeedSnapshots(store).install(
                key = key,
                source = manifest.source,
                existing = existing,
                libraries = { manifest.layout?.libraryRoots(it, manifest.target.gradleHome) },
            ) { system ->
                when (val extracted = extractIndexStorage(zip, system, manifest)) {
                    is Refinement.Rejected -> extracted
                    is Refinement.Refined -> {
                        val _ = restoreLibraryStamps(runtime, system, gradleHome, extracted.value)
                        Refinement.Refined(Unit)
                    }
                }
            }
    ) {
        WorkspaceSeedSnapshotInstall.Installed -> WorkspaceIndexImport.Installed(manifest.source.donor)
        WorkspaceSeedSnapshotInstall.Busy -> WorkspaceIndexImport.Busy
        WorkspaceSeedSnapshotInstall.Occupied -> WorkspaceIndexImport.Occupied
        is WorkspaceSeedSnapshotInstall.StoreRejected -> WorkspaceIndexImport.StoreRejected(installed.failure)
        is WorkspaceSeedSnapshotInstall.FillRejected ->
            when (val failure = installed.failure) {
                is IndexExtraction.Defect -> WorkspaceIndexImport.Defective(failure.defect)
                is IndexExtraction.Store -> WorkspaceIndexImport.StoreRejected(failure.failure)
            }
    }

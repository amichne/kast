package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.io.BufferedInputStream
import java.io.IOException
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

/**
 * Installs [input] as the seed snapshot for [runtime] and [gradleHome] in [store]. Every fact that differs from this
 * machine rejects before the store is touched, and a defective entry discards everything written.
 */
internal fun importWorkspaceIndex(
    store: ContainerStore,
    runtime: AdmittedContainerRuntime,
    gradleHome: Path,
    input: Path,
    existing: ExistingSnapshot = ExistingSnapshot.REPLACE,
): WorkspaceIndexImport {
    val stream =
        try {
            ZipInputStream(BufferedInputStream(Files.newInputStream(input)))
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
                installIndex(store, runtime, gradleHome, decision.key, manifest, zip, existing)
        }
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
                key,
                manifest.source,
                existing,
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

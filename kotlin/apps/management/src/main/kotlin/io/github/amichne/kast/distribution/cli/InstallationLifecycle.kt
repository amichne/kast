package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.INSTALLATION_MANIFEST_SCHEMA_VERSION
import io.github.amichne.kast.distribution.contract.INSTALLATION_SHUTDOWN_FENCE
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.InstallationShutdownRequest
import io.github.amichne.kast.distribution.contract.ManagementRoot
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.BasicFileAttributes
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

internal const val SHUTDOWN_FENCE = INSTALLATION_SHUTDOWN_FENCE
private const val RECORD_BYTES = 4096L
private const val CAPABILITY_BYTES = 64L
private val lifecycleIngressJson = Json { ignoreUnknownKeys = false }

/** Ownership is admitted before the shutdown fence or any process effect is issued. */
internal class InstallationLifecycle
private constructor(
    private val root: Path,
    private val installation: Path,
    private val home: Path,
    private val environment: Map<String, String>,
    private val manifest: BundledManifest,
    private val execution: LifecycleExecution,
) {
    private val shutdownFence: Path
        get() = ManagementRoot.of(root).management.shutdownFence

    private var fenceIdentity: FenceAttributes = FenceAttributes.Rejected

    /** Workspace leases, rather than process termination, exclude active managed requests. */
    fun fenceManagedProduct(): Refinement<Unit, ContainerFailure> =
        when (step(LifecycleOperation.STOP_FORCE, LifecycleStage.FENCE, ::fence)) {
            LifecycleEffect.Completed -> Refinement.Refined(Unit)
            is LifecycleEffect.Rejected -> Refinement.Rejected(ContainerFailure.FENCE_REJECTED)
        }

    /** Managed Host retirement excludes semantic effects through generation leases. */
    fun retireManagedCoordinator(): Refinement<Unit, ContainerFailure> =
        when (retireCoordinator()) {
            LifecycleEffect.Completed -> Refinement.Refined(Unit)
            is LifecycleEffect.Rejected -> Refinement.Rejected(ContainerFailure.SHUTDOWN_FAILED)
        }

    /** The coordinator's retirement, with the failure that names why it did not stop. */
    fun retireCoordinator(): LifecycleEffect =
        step(LifecycleOperation.STOP_FORCE, LifecycleStage.COORDINATOR, ::retireSemanticService)

    private fun retireSemanticService(): LifecycleEffect {
        val state = InstallationLayout.of(installation).state
        // Service startup must publish under state/coordinator (state/broker before) before it creates its socket.
        if (
            Files.notExists(state.coordinator, NOFOLLOW_LINKS) &&
                Files.notExists(state.legacyBrokers, NOFOLLOW_LINKS) &&
                Files.notExists(state.run.coordinatorSocket, NOFOLLOW_LINKS)
        )
            return LifecycleEffect.Completed
        return service(LifecycleServiceAction.RETIRE_SEMANTIC)
    }

    /** Only a committed removal journal may retain a fence created by this uninstall attempt. */
    fun <T> duringUninstallPreparation(action: () -> T): T {
        val absent = Files.notExists(shutdownFence, NOFOLLOW_LINKS)
        return try {
            action()
        } finally {
            if (
                absent &&
                    fenceIdentity is FenceAttributes.Read &&
                    Files.notExists(uninstallJournalPath(root), NOFOLLOW_LINKS)
            ) {
                when (val resumed = resume()) {
                    LifecycleEffect.Completed -> Unit
                    is LifecycleEffect.Rejected ->
                        execution.observe(
                            LifecycleObservation.rejected(
                                LifecycleOperation.STOP_FORCE,
                                LifecycleStage.FENCE,
                                resumed.failure,
                            )
                        )
                }
            }
        }
    }

    fun resume(): LifecycleEffect {
        val next = readBundledManifest(installation)
        if (next !is BundledManifestRead.Read || !supportsShutdown(installation, next.manifest))
            return LifecycleEffect.Rejected(LifecycleFailure.OWNERSHIP_UNPROVEN)
        if (fenceIdentity == FenceAttributes.Rejected) {
            when (val admitted = admitExistingFence()) {
                LifecycleEffect.Completed -> Unit
                is LifecycleEffect.Rejected -> return admitted
            }
        }
        val path = shutdownFence
        val current = attributes(path)
        if (current !is FenceAttributes.Read || current != fenceIdentity)
            return LifecycleEffect.Rejected(LifecycleFailure.FENCE_REJECTED)
        when (val admitted = admitExistingFence()) {
            LifecycleEffect.Completed -> Unit
            is LifecycleEffect.Rejected -> return admitted
        }
        return try {
            Files.delete(path)
            LifecycleEffect.Completed
        } catch (_: Exception) {
            LifecycleEffect.Rejected(LifecycleFailure.FILESYSTEM_REJECTED)
        }
    }

    private fun step(
        operation: LifecycleOperation,
        stage: LifecycleStage,
        action: () -> LifecycleEffect,
    ): LifecycleEffect {
        execution.observe(LifecycleObservation.started(operation, stage))
        val result =
            try {
                action()
            } catch (_: Exception) {
                LifecycleEffect.Rejected(LifecycleFailure.FILESYSTEM_REJECTED)
            }
        execution.observe(
            when (result) {
                LifecycleEffect.Completed -> LifecycleObservation.completed(operation, stage)
                is LifecycleEffect.Rejected -> LifecycleObservation.rejected(operation, stage, result.failure)
            }
        )
        return result
    }

    private fun fence(): LifecycleEffect {
        val path = shutdownFence
        val expected = InstallationShutdownRequest(installation.toString())
        if (!Files.exists(path, NOFOLLOW_LINKS)) {
            Files.writeString(
                path,
                managementJson.encodeToString(expected),
                StandardOpenOption.CREATE_NEW,
                StandardOpenOption.WRITE,
                NOFOLLOW_LINKS,
            )
        }
        return admitExistingFence()
    }

    /** A completed installation may resume an exact persisted request without issuing another shutdown. */
    private fun admitExistingFence(): LifecycleEffect {
        val path = shutdownFence
        val expected = InstallationShutdownRequest(installation.toString())
        val raw =
            readBoundedFile(path, RECORD_BYTES) ?: return LifecycleEffect.Rejected(LifecycleFailure.FENCE_REJECTED)
        val document =
            try {
                lifecycleIngressJson.decodeFromString<InstallationShutdownRequest>(raw)
            } catch (_: SerializationException) {
                return LifecycleEffect.Rejected(LifecycleFailure.FENCE_REJECTED)
            }
        if (document != expected) return LifecycleEffect.Rejected(LifecycleFailure.FENCE_REJECTED)
        return when (val observed = attributes(path)) {
            is FenceAttributes.Read -> {
                fenceIdentity = observed
                LifecycleEffect.Completed
            }
            FenceAttributes.Rejected -> LifecycleEffect.Rejected(LifecycleFailure.FENCE_REJECTED)
        }
    }

    private fun service(action: LifecycleServiceAction): LifecycleEffect {
        val layout = InstallationLayout.of(installation)
        val selected = layout.version.path
        val executable = layout.payload.serviceExecutable
        val current = readBundledManifest(selected)
        if (
            current !is BundledManifestRead.Read ||
                !payloadOwned(selected, current.manifest, InstallationLayout.Relative.SERVICE_EXECUTABLE.value)
        )
            return LifecycleEffect.Rejected(LifecycleFailure.OWNERSHIP_UNPROVEN)
        val selectedEnvironment = installationLifecycleEnvironment(home, selected, environment)
        return when (
            val result =
                execution.child.execute(listOf(executable.toString(), action.command), selected, selectedEnvironment)
        ) {
            is LifecycleChildObservation.Exited ->
                if (result.code == 0) LifecycleEffect.Completed
                else LifecycleEffect.Rejected(LifecycleFailure.CHILD_REJECTED, result.reported?.failure)
            LifecycleChildObservation.DeadlineExceeded ->
                LifecycleEffect.Rejected(LifecycleFailure.CHILD_DEADLINE_EXCEEDED)
            LifecycleChildObservation.Unavailable -> LifecycleEffect.Rejected(LifecycleFailure.CHILD_REJECTED)
        }
    }

    companion object {
        fun admitProduct(
            root: Path,
            home: Path,
            environment: Map<String, String>,
            platform: ContainerPlatform,
            execution: LifecycleExecution,
        ): Refinement<InstallationLifecycle, ContainerFailure> = containerFiles {
            val installation = ManagementRoot.of(root).management.installation
            when (val selected = InstalledProductSelection.read(installation, platform)) {
                is Refinement.Rejected -> return@containerFiles selected
                is Refinement.Refined -> Unit
            }
            val read = readBundledManifest(installation)
            if (
                read !is BundledManifestRead.Read ||
                    !supportsShutdown(installation, read.manifest) ||
                    !payloadOwned(installation, read.manifest, InstallationLayout.Relative.SERVICE_EXECUTABLE.value)
            )
                Refinement.Rejected(ContainerFailure.INVALID_RECORD)
            else
                Refinement.Refined(
                    InstallationLifecycle(root, installation, home, environment, read.manifest, execution)
                )
        }
    }
}

private sealed interface FenceAttributes {
    data class Read(val key: Any) : FenceAttributes

    data object Rejected : FenceAttributes
}

private fun attributes(path: Path): FenceAttributes =
    try {
        val value = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        val key = value.fileKey()
        if (value.isRegularFile && key != null) FenceAttributes.Read(key) else FenceAttributes.Rejected
    } catch (_: Exception) {
        FenceAttributes.Rejected
    }

private fun supportsShutdown(installation: Path, manifest: BundledManifest): Boolean =
    payloadOwned(installation, manifest, InstallationLayout.Relative.SHUTDOWN_CAPABILITY.value) &&
        readBoundedFile(InstallationLayout.of(installation).payload.shutdownCapability, CAPABILITY_BYTES) == "1\n"

internal fun payloadOwned(
    installation: Path,
    manifest: BundledManifest,
    relative: String,
    logicalRoot: Path = installation,
): Boolean {
    val entry = manifest.payloadFiles.singleOrNull { it.path == relative } ?: return false
    val path = installation.resolve(relative)
    return manifest.schemaVersion == INSTALLATION_MANIFEST_SCHEMA_VERSION &&
        manifest.installationRoot == logicalRoot.toString() &&
        Files.isRegularFile(path, NOFOLLOW_LINKS) &&
        path.toRealPath() == path &&
        entry.sha256 == "sha256:${sha256(path)}"
}

private enum class LifecycleServiceAction(val command: String) {
    RETIRE_SEMANTIC("retire-semantic"),
    DISABLE("disable"),
}

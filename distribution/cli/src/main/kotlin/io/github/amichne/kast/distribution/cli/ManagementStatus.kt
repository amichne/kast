package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostedServiceStatus
import io.github.amichne.kast.distribution.contract.INSTALLATION_MANIFEST_SCHEMA_VERSION
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.InstalledBuildIdentity
import io.github.amichne.kast.distribution.contract.ManagementRoot
import io.github.amichne.kast.distribution.contract.UpdatePolicy
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.Transient
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** The command the caller ran, as the Control executable passes it to the JVM entry. */
const val CONTROL_COMMAND_PROPERTY = "kast.command"

internal fun printManagementStatus(
    root: Path,
    json: Boolean,
    scope: WorkspaceScope = WorkspaceScope.Current,
) {
    // The Control executable replaces itself with the JVM, so it names the command the caller ran.
    val commandPath =
        (System.getProperty(CONTROL_COMMAND_PROPERTY)?.let(Path::of)
                ?: ProcessHandle.current().info().command().map(Path::of).orElse(null))
            ?.toAbsolutePath()
            ?.normalize()
            ?.toString() ?: "unavailable"
    val status = readStatus(root, commandPath, scope, Path.of("").toAbsolutePath())
    if (json) println(status.asJson()) else println(status.asText())
}

@Serializable
internal enum class ObservationState {
    VERIFIED,
    UNAVAILABLE,
}

@Serializable
internal data class Observation<T>(
    val state: ObservationState,
    val value: T? = null,
    val reason: String? = null,
) {
    companion object {
        fun <T> verified(value: T): Observation<T> = Observation(ObservationState.VERIFIED, value)

        fun <T> unavailable(reason: String): Observation<T> = Observation(ObservationState.UNAVAILABLE, reason = reason)
    }
}

@Serializable
internal data class InstallationStatus(
    val commandPath: String,
    val resolvedInstallationPath: Observation<String>,
    val installedVersion: Observation<String>,
    val loadedVersion: Observation<String>,
    val activeWorkspaces: Observation<List<String>>,
    val liveConnections: Observation<Int>,
    val oneShotRequestsInFlight: Observation<Int>,
    val hostedServices: Observation<List<HostedServiceStatus>>,
    val installedBuild: Observation<InstalledBuildIdentity> = Observation.unavailable("build_identity_unrecorded"),
    val updatePolicy: Observation<UpdatePolicy> = Observation.unavailable("update_policy_unavailable"),
    val unresolvedTransaction: Observation<PendingInstallationRecords> =
        Observation.unavailable("transaction_state_unavailable"),
    val applicationHost: Observation<LoadedApplicationHost> = Observation.unavailable("application_host_unavailable"),
    val product: Observation<InstalledProductReference> = Observation.unavailable("product_unrecorded"),
    val workspaces: Observation<List<ManagedWorkspaceStatus>> = Observation.unavailable("workspace_scope_unavailable"),
)

@Serializable
private data class InstalledManifest(
    val schemaVersion: Int,
    val semanticVersion: String,
    val installationRoot: String,
)

internal val managementJson = Json {
    encodeDefaults = true
    ignoreUnknownKeys = false
}
private val manifestJson = Json { ignoreUnknownKeys = true }

@Suppress("CognitiveComplexMethod", "CyclomaticComplexMethod")
internal fun readStatus(
    root: Path,
    commandPath: String,
    scope: WorkspaceScope = WorkspaceScope.Current,
    directory: Path = root,
): InstallationStatus {
    val receipt = readReceipt(root)
    val installation = resolvedInstallation(root, receipt)
    val installedVersion = installation?.let(::readInstalledVersion)
    val runtime = installation?.let(::observeRuntime)
    val noRuntimeProjection = "runtime_projection_unavailable"
    return InstallationStatus(
        commandPath = commandPath,
        resolvedInstallationPath =
            installation?.let { Observation.verified(it.toString()) }
                ?: Observation.unavailable("installation_unavailable"),
        installedVersion =
            installedVersion?.let { Observation.verified(it) }
                ?: Observation.unavailable("installed_version_unavailable"),
        loadedVersion = runtime?.loadedVersion ?: Observation.unavailable(noRuntimeProjection),
        activeWorkspaces = runtime?.activeWorkspaces ?: Observation.unavailable(noRuntimeProjection),
        liveConnections = runtime?.liveConnections ?: Observation.unavailable(noRuntimeProjection),
        oneShotRequestsInFlight =
            installation?.let(::observeOneShotRequests) ?: Observation.unavailable(noRuntimeProjection),
        hostedServices = runtime?.hostedServices ?: Observation.unavailable(noRuntimeProjection),
        installedBuild =
            if (receipt is ReceiptRead.Read) Observation.verified(receipt.receipt.installedBuild)
            else Observation.unavailable("receipt_unavailable"),
        updatePolicy =
            if (receipt is ReceiptRead.Read) Observation.verified(receipt.receipt.updatePolicy)
            else Observation.unavailable("receipt_unavailable"),
        unresolvedTransaction = passiveTransactionState(root, receipt),
        applicationHost =
            if (receipt is ReceiptRead.Read) Observation.unavailable("WORKSPACE_SCOPED")
            else
                ManagementRoot.of(root).management.userHome?.let { readApplicationHost(root, it) }
                    ?: Observation.unavailable("user_home_unavailable"),
        product =
            if (receipt is ReceiptRead.Read) Observation.verified(receipt.receipt.product)
            else Observation.unavailable("receipt_unavailable"),
        workspaces = readWorkspaceStatuses(root, scope, directory),
    )
}

private const val INSTALLED_MANIFEST_BYTES = 67_108_864L

private fun readInstalledVersion(selected: Path): String? =
    readBoundedFile(InstallationLayout.of(selected).payload.manifest, INSTALLED_MANIFEST_BYTES)
        ?.let { raw ->
            try {
                manifestJson.decodeFromString<InstalledManifest>(raw)
            } catch (_: SerializationException) {
                null
            }
        }
        ?.takeIf {
            it.schemaVersion == INSTALLATION_MANIFEST_SCHEMA_VERSION &&
                it.installationRoot == selected.toString() &&
                Regex("[0-9]+\\.[0-9]+\\.[0-9]+").matches(it.semanticVersion)
        }
        ?.semanticVersion

@Serializable
internal enum class PendingInstallationRecord {
    SHUTDOWN_FENCE,
    REPLACEMENT_RECEIPT,
    REPLACEMENT_STORAGE,
}

@Serializable
internal data class PendingInstallationRecords(
    val records: List<PendingInstallationRecord>,
    @Transient val localArtifactRequired: Boolean = false,
)

private fun passiveTransactionState(root: Path, receipt: ReceiptRead): Observation<PendingInstallationRecords> {
    val pending = pendingInstallationRecords(root)
    if (
        pending.records != listOf(PendingInstallationRecord.SHUTDOWN_FENCE) ||
            receipt !is ReceiptRead.Read ||
            receipt.receipt.updatePolicy !is UpdatePolicy.PinnedBuild
    )
        return Observation.verified(pending)
    // A local build and a published preview can have the same tag. Check the owned payload without fetching it.
    val selection = installedRepairSelection(root)
    val local = selection == SelectionAdmission.Rejected(BuildSelectionFailure.LOCAL_ARTIFACT_REQUIRED)
    return Observation.verified(pending.copy(localArtifactRequired = local))
}

internal fun pendingInstallationRecords(root: Path): PendingInstallationRecords {
    val management = ManagementRoot.of(root).management
    val pending = buildList {
        if (Files.exists(management.shutdownFence, LinkOption.NOFOLLOW_LINKS))
            add(PendingInstallationRecord.SHUTDOWN_FENCE)
        val replacement = management.replacementRecovery
        if (Files.exists(replacement.resolve("receipt.json"), LinkOption.NOFOLLOW_LINKS))
            add(PendingInstallationRecord.REPLACEMENT_RECEIPT)
        else if (Files.exists(replacement, LinkOption.NOFOLLOW_LINKS))
            add(PendingInstallationRecord.REPLACEMENT_STORAGE)
    }
    return PendingInstallationRecords(pending)
}

private fun resolvedInstallation(root: Path, receipt: ReceiptRead): Path? {
    if (receipt !is ReceiptRead.Read) return null
    return try {
        selectedInstallation(root).version.path
    } catch (_: ManagementRejected) {
        null
    }
}

internal fun readBoundedFile(path: Path, maximumBytes: Long): String? =
    try {
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) > maximumBytes) null
        else
            Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS).use { input ->
                val bytes = input.readNBytes((maximumBytes + 1).toInt())
                bytes.takeIf { it.size <= maximumBytes }?.decodeToString(throwOnInvalidSequence = true)
            }
    } catch (_: Exception) {
        null
    }

internal fun InstallationStatus.asJson(): String = managementJson.encodeToString(this)

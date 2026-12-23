@file:Suppress("MagicNumber") // WebSocket frame constants and fixed protocol schema versions.

package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostedServiceStatus
import io.github.amichne.kast.distribution.contract.INSTALLATION_MANIFEST_SCHEMA_VERSION
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonIgnoreUnknownKeys

internal const val MAXIMUM_RUNTIME_RECORD_BYTES = 8192L
internal const val LOADED_VERSION_UNAVAILABLE = "loaded_version_unavailable"
internal const val HOST_EVIDENCE_REJECTED = "host_evidence_rejected"
private val observationJson = Json { encodeDefaults = true }

@Serializable
private data class RuntimeStatusRequest(val type: RuntimeRequestType = RuntimeRequestType.STATUS, val version: Int = 1)

@Serializable
private enum class RuntimeRequestType {
    @SerialName("status") STATUS
}

@Serializable
private enum class RuntimeResponseType {
    @SerialName("status") STATUS
}

@Serializable
private data class RuntimeStatusResponse(
    val type: RuntimeResponseType,
    val coordinator: RuntimeCoordinator,
    val projection: RuntimeProjection? = null,
)

@Serializable
@OptIn(ExperimentalSerializationApi::class)
@JsonIgnoreUnknownKeys
private data class RuntimeCoordinator(
    val installationId: String,
    val stateEpoch: String,
    val serviceGeneration: String,
    val configurationIdentity: String,
)

@Serializable
internal data class RuntimeProjection(
    val loadedVersion: String?,
    val activeWorkspaces: List<String>,
    val liveConnections: Int?,
    val hostedServices: List<HostedServiceStatus>? = null,
)

@Serializable
@OptIn(ExperimentalSerializationApi::class)
@JsonIgnoreUnknownKeys
internal data class RuntimeInstallDocument(val schemaVersion: Int, val installationRoot: String)

@Serializable
internal enum class RuntimeObservationFailure {
    COORDINATOR_NOT_RUNNING,
    COORDINATOR_SOCKET_REMAINS,
    COORDINATOR_SOCKET_MISMATCH,
    COORDINATOR_SOCKET_UNRECORDED,
    COORDINATOR_SOCKET_UNVERIFIED,
    COORDINATOR_STARTING,
    COORDINATOR_STARTUP_REJECTED,
    NOT_OBSERVED_BY_COORDINATOR,
    MANIFEST_UNAVAILABLE,
    MANIFEST_REJECTED,
    READINESS_UNAVAILABLE,
    READINESS_REJECTED,
    CONFIGURATION_UNAVAILABLE,
    CONFIGURATION_REJECTED,
    SOCKET_UNAVAILABLE,
    EXCHANGE_UNAVAILABLE,
    RESPONSE_REJECTED,
    IDENTITY_MISMATCH,
    PROJECTION_UNAVAILABLE,
    PROJECTION_REJECTED,
}

internal sealed interface PassiveRuntimeObservation {
    val loadedVersion: Observation<String>
    val activeWorkspaces: Observation<List<String>>
    val liveConnections: Observation<Int>
    val hostedServices: Observation<List<HostedServiceStatus>>

    data class Observed(
        val generation: RuntimeServiceGeneration,
        override val loadedVersion: Observation<String>,
        override val activeWorkspaces: Observation<List<String>>,
        override val liveConnections: Observation<Int>,
        override val hostedServices: Observation<List<HostedServiceStatus>>,
    ) : PassiveRuntimeObservation

    data class Rejected(val failure: RuntimeObservationFailure) : PassiveRuntimeObservation {
        override val loadedVersion: Observation<String>
            get() = Observation.unavailable(failure.name)

        override val activeWorkspaces: Observation<List<String>>
            get() = Observation.unavailable(failure.name)

        override val liveConnections: Observation<Int>
            get() = Observation.unavailable(failure.name)

        override val hostedServices: Observation<List<HostedServiceStatus>>
            get() = Observation.unavailable(failure.name)
    }
}

internal fun observeRuntime(
    installation: Path,
    exchange: (Path, String) -> String? = ::boundedExchange,
): PassiveRuntimeObservation = observeSemanticCoordinator(installation, exchange)

internal fun readRuntimeManifest(installation: Path): Refinement<RuntimeInstallDocument, RuntimeObservationFailure> {
    val raw =
        readBoundedFile(InstallationLayout.of(installation).payload.manifest, 67_108_864)
            ?: return Refinement.Rejected(RuntimeObservationFailure.MANIFEST_UNAVAILABLE)
    val manifest =
        try {
            observationJson.decodeFromString<RuntimeInstallDocument>(raw)
        } catch (_: SerializationException) {
            return Refinement.Rejected(RuntimeObservationFailure.MANIFEST_REJECTED)
        }
    return if (
        manifest.schemaVersion != INSTALLATION_MANIFEST_SCHEMA_VERSION ||
            manifest.installationRoot != installation.toString()
    )
        Refinement.Rejected(RuntimeObservationFailure.MANIFEST_REJECTED)
    else Refinement.Refined(manifest)
}

/** One bounded status exchange, admitted only from the exact published owner. */
internal fun exchangeStatus(
    socket: Path,
    installationId: String,
    stateEpoch: String,
    generation: RuntimeServiceGeneration,
    exchange: (Path, String) -> String?,
): Refinement<RuntimeProjection, RuntimeObservationFailure> {
    val response =
        exchange(socket, runtimeStatusRequestDocument())
            ?: return Refinement.Rejected(RuntimeObservationFailure.EXCHANGE_UNAVAILABLE)
    val status =
        try {
            observationJson.decodeFromString<RuntimeStatusResponse>(response)
        } catch (_: SerializationException) {
            return Refinement.Rejected(RuntimeObservationFailure.RESPONSE_REJECTED)
        }
    if (
        status.coordinator.installationId != installationId ||
            status.coordinator.stateEpoch != stateEpoch ||
            status.coordinator.serviceGeneration != generation.value
    )
        return Refinement.Rejected(RuntimeObservationFailure.IDENTITY_MISMATCH)
    val projection = status.projection ?: return Refinement.Rejected(RuntimeObservationFailure.PROJECTION_UNAVAILABLE)
    if (
        projection.activeWorkspaces.size > 256 ||
            projection.activeWorkspaces.any {
                try {
                    !Path.of(it).isAbsolute
                } catch (_: IllegalArgumentException) {
                    true
                }
            }
    )
        return Refinement.Rejected(RuntimeObservationFailure.PROJECTION_REJECTED)
    return Refinement.Refined(projection)
}

internal fun RuntimeProjection.observedVersion(): Observation<String> =
    loadedVersion?.takeIf { Regex("[0-9]+\\.[0-9]+\\.[0-9]+").matches(it) }?.let(Observation.Companion::verified)
        ?: Observation.unavailable(LOADED_VERSION_UNAVAILABLE)

internal fun runtimeStatusRequestDocument(): String = observationJson.encodeToString(RuntimeStatusRequest())

/** Recheck the management DTO boundary before exposing live compatibility to the command user. */
internal fun projectHostedServices(hosts: List<HostedServiceStatus>?): Observation<List<HostedServiceStatus>> {
    if (hosts.isNullOrEmpty()) return Observation.unavailable("host_evidence_unavailable")
    if (hosts.size > 256 || hosts.any { !validHostedServiceStatus(it) })
        return Observation.unavailable(HOST_EVIDENCE_REJECTED)
    return Observation.verified(hosts)
}

private fun validObservedPath(raw: String): Boolean =
    try {
        val root = Path.of(raw)
        root.isAbsolute && root.normalize() == root
    } catch (_: IllegalArgumentException) {
        false
    }

private fun validHostedServiceStatus(status: HostedServiceStatus): Boolean =
    when (status) {
        is HostedServiceStatus.Compatible ->
            validObservedPath(status.root) &&
                validHostIdentity(status.host, status.hostPid) &&
                validHostedPluginVersion(status.hostedPluginVersion)
        is HostedServiceStatus.Incompatible ->
            validObservedPath(status.root) &&
                validHostIdentity(status.host, status.hostPid) &&
                validHostedPluginVersion(status.hostedPluginVersion)
        is HostedServiceStatus.Unavailable -> validObservedPath(status.root)
        is HostedServiceStatus.RegistryUnavailable -> validObservedPath(status.registryPath)
    }

private fun validHostedPluginVersion(version: String): Boolean =
    Regex("[0-9]+\\.[0-9]+\\.[0-9]+(?:-[0-9]+-g[0-9a-f]{7,40})?").matches(version)

private fun validHostIdentity(host: String, pid: Long): Boolean =
    pid > 0 &&
        try {
            java.util.UUID.fromString(host).toString() == host
        } catch (_: IllegalArgumentException) {
            false
        }

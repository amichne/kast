package io.github.amichne.kast.coordinator

import io.github.amichne.kast.distribution.contract.ControlDistributionLimits
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationOperationalLimit
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationScope
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationUnit
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.MAXIMUM_TRANSPORT_BYTES
import io.github.amichne.kast.protocol.registry.OperationExecutionBudget

/**
 * Fixed production limits and policy defaults; both runtime admission and inspection use these owners. Defaults remain
 * injectable at their existing typed policy boundaries. Per-phase deadlines are not aggregate bounds.
 */
object CoordinatorOperationalLimits {
    const val maximumMessageBytes: Int = MAXIMUM_TRANSPORT_BYTES
    const val maximumConnections: Int = 8
    const val inFlightCallsPerConnection: Int = 8
    const val inFlightCallsPerProvider: Int = 4
    const val maximumDescriptorCount: Int = 64
    const val maximumCatalogBytes: Int = 1_024 * 1_024
    const val toolRpcEnvelopeAllowanceBytes: Int = 4_096
    // Reserve the existing RPC envelope inside the representable frame, rather than imposing another payload policy.
    const val maximumToolArgumentBytes: Int = MAXIMUM_TRANSPORT_BYTES - toolRpcEnvelopeAllowanceBytes
    const val maximumToolResultBytes: Int = MAXIMUM_TRANSPORT_BYTES - toolRpcEnvelopeAllowanceBytes
    const val maximumToolRpcResponseBytes: Int = maximumToolResultBytes + toolRpcEnvelopeAllowanceBytes
    const val defaultWorkspaceQueued: Int = 32
    const val maximumWorkspaceQueued: Int = 4_096
    const val maximumWorkspaceEvents: Int = 128
    const val maximumSessionEvents: Int = 128
    const val maximumTaskSessions: Int = 4_096
    const val maximumRuntimeConnections: Int = 32
    const val defaultCodexSchemaBytes: Int = 16 * 1_024 * 1_024
    const val installedCodexSchemaBytes: Int = 32 * 1_024 * 1_024
    const val maximumCodexSchemaFiles: Int = 2_048
    const val maximumCodexCommandOutputBytes: Int = 1_024 * 1_024
    const val maximumProcessInputBytes: Int = MAXIMUM_TRANSPORT_BYTES
    const val maximumProcessOutputBytes: Int = MAXIMUM_TRANSPORT_BYTES
    const val maximumGradleOutputBytes: Int = 512 * 1_024
    const val maximumKastVersionBytes: Int = 4 * 1_024
    const val maximumKastOutputBytes: Int = maximumToolResultBytes
    const val maximumWorkspaces: Int = 256
    const val maximumRegistryBytes: Int = 1_048_576
    const val maximumInvocations: Int = 4_096
    const val maximumServerRequests: Int = 4_096
    const val sessionChannelCapacity: Int = 256
    const val maximumSeedConsentBytes: Int = 4_096
    const val maximumControlStateBytes: Int = 16_384
    const val maximumDesktopInspectionBytes: Int = 1_024
    const val maximumClientMessageBytes: Int = MAXIMUM_TRANSPORT_BYTES
    const val maximumInventoryEntries: Int = ControlDistributionLimits.maximumEntryCount
    const val maximumInventoryBytes: Long = ControlDistributionLimits.maximumPayloadBytes
    const val maximumEpochBytes: Int = 1_024
    const val maximumObserverDiffBytes: Int = 512 * 1_024
    const val maximumObserverChangeFiles: Int = 64
    const val maximumHostArgumentCount: Int = 256
    const val maximumHostArgumentBytes: Int = 65_536
    val upstreamStartup: ElapsedTimeLimitMillis
        get() = OperationExecutionBudget.LOCAL_QUALIFICATION

    val providerStartup: ElapsedTimeLimitMillis
        get() = OperationExecutionBudget.PROVIDER_QUALIFICATION

    val workspaceQueueWait: ElapsedTimeLimitMillis
        get() = OperationExecutionBudget.LOCAL_QUALIFICATION

    /** Workspace readiness plus four minutes: the longest interaction a coordinator client may hold. */
    val workspaceInteraction: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(OperationExecutionBudget.WORKSPACE_READINESS.value + 240_000)

    val maximumProcessTimeout: ElapsedTimeLimitMillis
        get() = workspaceInteraction

    val gradleInvocation: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(30_000)

    val codexQualification: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(30_000)

    val maximumKastQualification: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(300_000)

    val readinessExchange: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(3_000)

    val serviceChildPhases: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(90_000)

    val serviceStartup: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(120_000)

    val serviceRetirement: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(10_000)

    val serviceStartLock: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(180_000)

    val serviceLockPoll: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(25)

    val servicePoll: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(50)

    val launchctlInvocation: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(5_000)

    val clientConnect: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(10_000)

    val clientProcessRetirementWait: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(2_000)

    val upstreamProcessRetirementWait: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(2_000)

    val clientShutdown: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(10_000)

    val desktopShutdown: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(10_000)

    val desktopInspection: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(5_000)

    val managementExchange: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(5_000)

    val managementConnect: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(2_000)

    val processRetirementWait: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(250)

    val seedConsent: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(60_000)

    val workerStartupJoin: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(10_000)

    val workerControlHandshake: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(10_000)

    val workerShutdownJoin: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(10_000)

    val connectionInitialization: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(10_000)

    val serverShutdownGrace: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(500)

    val serverShutdown: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(2_000)

    val serverFailedStartupShutdown: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(1_000)

    val upstreamHealthPoll: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(25)

    val sessionSend: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(5_000)

    val sessionClose: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(2_000)

    val declarations: List<ConfigurationOperationalLimit>
        get() =
            listOf(
                declaration(
                    "coordinator.host.argument.maximum_bytes",
                    maximumHostArgumentBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.HOST_PROFILE,
                    "maximumHostArgumentBytes",
                ),
                declaration(
                    "coordinator.host.argument.maximum_count",
                    maximumHostArgumentCount.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.HOST_PROFILE,
                    "maximumHostArgumentCount",
                ),
                declaration(
                    "coordinator.observer.change.maximum_files",
                    maximumObserverChangeFiles.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.REQUEST,
                    "maximumObserverChangeFiles",
                ),
                declaration(
                    "coordinator.observer.diff.maximum_bytes",
                    maximumObserverDiffBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumObserverDiffBytes",
                ),
                declaration(
                    "coordinator.message.maximum_bytes",
                    maximumMessageBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumMessageBytes",
                ),
                declaration(
                    "coordinator.connections.maximum",
                    maximumConnections.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.INSTALLATION,
                    "maximumConnections",
                ),
                declaration(
                    "coordinator.calls.per_connection",
                    inFlightCallsPerConnection.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.HOST_PROFILE,
                    "inFlightCallsPerConnection",
                ),
                declaration(
                    "coordinator.calls.per_provider",
                    inFlightCallsPerProvider.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.HOST_PROFILE,
                    "inFlightCallsPerProvider",
                ),
                declaration(
                    "coordinator.catalog.maximum_descriptors",
                    maximumDescriptorCount.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.HOST_PROFILE,
                    "maximumDescriptorCount",
                ),
                declaration(
                    "coordinator.catalog.maximum_bytes",
                    maximumCatalogBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.HOST_PROFILE,
                    "maximumCatalogBytes",
                ),
                declaration(
                    "coordinator.tool.argument.maximum_bytes",
                    maximumToolArgumentBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumToolArgumentBytes",
                ),
                declaration(
                    "coordinator.tool.result.maximum_bytes",
                    maximumToolResultBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumToolResultBytes",
                ),
                declaration(
                    "coordinator.workspace.queue.default",
                    defaultWorkspaceQueued.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.WORKSPACE,
                    "defaultWorkspaceQueued",
                ),
                declaration(
                    "coordinator.workspace.queue.maximum",
                    maximumWorkspaceQueued.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.WORKSPACE,
                    "maximumWorkspaceQueued",
                ),
                declaration(
                    "coordinator.workspace.events.maximum",
                    maximumWorkspaceEvents.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.INSTALLATION,
                    "maximumWorkspaceEvents",
                ),
                declaration(
                    "coordinator.session.events.maximum",
                    maximumSessionEvents.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.INSTALLATION,
                    "maximumSessionEvents",
                ),
                declaration(
                    "coordinator.tasks.maximum",
                    maximumTaskSessions.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.INSTALLATION,
                    "maximumTaskSessions",
                ),
                declaration(
                    "coordinator.runtime.connections.maximum",
                    maximumRuntimeConnections.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.INSTALLATION,
                    "maximumRuntimeConnections",
                ),
                declaration(
                    "coordinator.codex.schema.default_bytes",
                    defaultCodexSchemaBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.HOST_PROFILE,
                    "defaultCodexSchemaBytes",
                ),
                declaration(
                    "coordinator.codex.schema.installed_bytes",
                    installedCodexSchemaBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.HOST_PROFILE,
                    "installedCodexSchemaBytes",
                ),
                declaration(
                    "coordinator.codex.schema.maximum_files",
                    maximumCodexSchemaFiles.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.HOST_PROFILE,
                    "maximumCodexSchemaFiles",
                ),
                declaration(
                    "coordinator.codex.command.maximum_output_bytes",
                    maximumCodexCommandOutputBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumCodexCommandOutputBytes",
                ),
                declaration(
                    "coordinator.process.maximum_input_bytes",
                    maximumProcessInputBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumProcessInputBytes",
                ),
                declaration(
                    "coordinator.process.maximum_output_bytes",
                    maximumProcessOutputBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumProcessOutputBytes",
                ),
                declaration(
                    "coordinator.gradle.maximum_output_bytes",
                    maximumGradleOutputBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumGradleOutputBytes",
                ),
                declaration(
                    "coordinator.kast.version.maximum_bytes",
                    maximumKastVersionBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumKastVersionBytes",
                ),
                declaration(
                    "coordinator.kast.maximum_output_bytes",
                    maximumKastOutputBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumKastOutputBytes",
                ),
                declaration(
                    "coordinator.registry.maximum_workspaces",
                    maximumWorkspaces.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.INSTALLATION,
                    "maximumWorkspaces",
                ),
                declaration(
                    "coordinator.registry.maximum_bytes",
                    maximumRegistryBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.INSTALLATION,
                    "maximumRegistryBytes",
                ),
                declaration(
                    "coordinator.invocations.maximum",
                    maximumInvocations.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.INSTALLATION,
                    "maximumInvocations",
                ),
                declaration(
                    "coordinator.server_requests.maximum",
                    maximumServerRequests.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.INSTALLATION,
                    "maximumServerRequests",
                ),
                declaration(
                    "coordinator.session.channel_capacity",
                    sessionChannelCapacity.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.HOST_PROFILE,
                    "sessionChannelCapacity",
                ),
                declaration(
                    "coordinator.seed.consent.maximum_bytes",
                    maximumSeedConsentBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumSeedConsentBytes",
                ),
                declaration(
                    "coordinator.control.state.maximum_bytes",
                    maximumControlStateBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.INSTALLATION,
                    "maximumControlStateBytes",
                ),
                declaration(
                    "coordinator.desktop.inspection.maximum_bytes",
                    maximumDesktopInspectionBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumDesktopInspectionBytes",
                ),
                declaration(
                    "coordinator.client.maximum_message_bytes",
                    maximumClientMessageBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumClientMessageBytes",
                ),
                declaration(
                    "coordinator.inventory.maximum_entries",
                    maximumInventoryEntries.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.INSTALLATION,
                    "maximumInventoryEntries",
                ),
                declaration(
                    "coordinator.inventory.maximum_bytes",
                    maximumInventoryBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.INSTALLATION,
                    "maximumInventoryBytes",
                ),
                declaration(
                    "coordinator.epoch.maximum_bytes",
                    maximumEpochBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.INSTALLATION,
                    "maximumEpochBytes",
                ),
                declaration(
                    "coordinator.upstream_startup",
                    upstreamStartup.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "upstreamStartup",
                ),
                declaration(
                    "coordinator.provider.startup",
                    providerStartup.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "providerStartup",
                ),
                declaration(
                    "coordinator.workspace.queue.wait",
                    workspaceQueueWait.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.WORKSPACE,
                    "workspaceQueueWait",
                ),
                declaration(
                    "coordinator.workspace.interaction",
                    workspaceInteraction.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.WORKSPACE,
                    "workspaceInteraction",
                ),
                declaration(
                    "coordinator.process.maximum_timeout",
                    maximumProcessTimeout.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "maximumProcessTimeout",
                ),
                declaration(
                    "coordinator.gradle.invocation",
                    gradleInvocation.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "gradleInvocation",
                ),
                declaration(
                    "coordinator.codex.qualification",
                    codexQualification.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "codexQualification",
                ),
                declaration(
                    "coordinator.kast.qualification.maximum",
                    maximumKastQualification.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "maximumKastQualification",
                ),
                declaration(
                    "coordinator.readiness.exchange",
                    readinessExchange.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "readinessExchange",
                ),
                declaration(
                    "coordinator.service.child_phases",
                    serviceChildPhases.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "serviceChildPhases",
                ),
                declaration(
                    "coordinator.service.startup",
                    serviceStartup.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.INSTALLATION,
                    "serviceStartup",
                ),
                declaration(
                    "coordinator.service.retirement",
                    serviceRetirement.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.INSTALLATION,
                    "serviceRetirement",
                ),
                declaration(
                    "coordinator.service.start_lock",
                    serviceStartLock.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.INSTALLATION,
                    "serviceStartLock",
                ),
                declaration(
                    "coordinator.service.lock_poll",
                    serviceLockPoll.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.INSTALLATION,
                    "serviceLockPoll",
                ),
                declaration(
                    "coordinator.service.poll",
                    servicePoll.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.INSTALLATION,
                    "servicePoll",
                ),
                declaration(
                    "coordinator.launchctl.invocation",
                    launchctlInvocation.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.INSTALLATION,
                    "launchctlInvocation",
                ),
                declaration(
                    "coordinator.client.connect",
                    clientConnect.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "clientConnect",
                ),
                declaration(
                    "coordinator.client.process_retirement_wait",
                    clientProcessRetirementWait.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "clientProcessRetirementWait",
                ),
                declaration(
                    "coordinator.upstream.process_retirement_wait",
                    upstreamProcessRetirementWait.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "upstreamProcessRetirementWait",
                ),
                declaration(
                    "coordinator.client.shutdown",
                    clientShutdown.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "clientShutdown",
                ),
                declaration(
                    "coordinator.desktop.shutdown_phase",
                    desktopShutdown.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "desktopShutdown",
                ),
                declaration(
                    "coordinator.desktop.inspection",
                    desktopInspection.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "desktopInspection",
                ),
                declaration(
                    "coordinator.management.exchange",
                    managementExchange.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "managementExchange",
                ),
                declaration(
                    "coordinator.management.connect",
                    managementConnect.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "managementConnect",
                ),
                declaration(
                    "coordinator.process.retirement_wait",
                    processRetirementWait.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "processRetirementWait",
                ),
                declaration(
                    "coordinator.seed.consent",
                    seedConsent.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "seedConsent",
                ),
                declaration(
                    "coordinator.worker.startup_join",
                    workerStartupJoin.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.WORKSPACE,
                    "workerStartupJoin",
                ),
                declaration(
                    "coordinator.worker.control_handshake",
                    workerControlHandshake.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "workerControlHandshake",
                ),
                declaration(
                    "coordinator.worker.shutdown_join",
                    workerShutdownJoin.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.INSTALLATION,
                    "workerShutdownJoin",
                ),
                declaration(
                    "coordinator.connection.initialization",
                    connectionInitialization.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "connectionInitialization",
                ),
                declaration(
                    "coordinator.server.shutdown_grace",
                    serverShutdownGrace.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.INSTALLATION,
                    "serverShutdownGrace",
                ),
                declaration(
                    "coordinator.server.shutdown",
                    serverShutdown.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.INSTALLATION,
                    "serverShutdown",
                ),
                declaration(
                    "coordinator.server.failed_startup_shutdown",
                    serverFailedStartupShutdown.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.INSTALLATION,
                    "serverFailedStartupShutdown",
                ),
                declaration(
                    "coordinator.upstream.health_poll",
                    upstreamHealthPoll.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "upstreamHealthPoll",
                ),
                declaration(
                    "coordinator.session.send",
                    sessionSend.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "sessionSend",
                ),
                declaration(
                    "coordinator.session.close",
                    sessionClose.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.HOST_PROFILE,
                    "sessionClose",
                ),
            )

    private fun declaration(
        key: String,
        value: Long,
        unit: ConfigurationUnit,
        scope: ConfigurationScope,
        property: String,
    ) = ConfigurationOperationalLimit(key, ":coordinator", value, unit, scope, "CoordinatorOperationalLimits.$property")
}

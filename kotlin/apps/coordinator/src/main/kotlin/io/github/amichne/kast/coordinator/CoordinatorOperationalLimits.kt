package io.github.amichne.kast.coordinator

import io.github.amichne.kast.distribution.contract.ControlDistributionLimits
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationOperationalLimit
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationScope
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationUnit
import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.MAXIMUM_TRANSPORT_BYTES

/**
 * Fixed production limits and policy defaults; both runtime admission and inspection use these owners. Defaults remain
 * injectable at their existing typed policy boundaries. Per-phase deadlines are not aggregate bounds.
 */
object CoordinatorOperationalLimits {
    const val maximumMessageBytes: Int = MAXIMUM_TRANSPORT_BYTES
    const val toolRpcEnvelopeAllowanceBytes: Int = 4_096
    // Reserve the existing RPC envelope inside the representable frame, rather than imposing another payload policy.
    const val maximumToolArgumentBytes: Int = MAXIMUM_TRANSPORT_BYTES - toolRpcEnvelopeAllowanceBytes
    const val maximumToolResultBytes: Int = MAXIMUM_TRANSPORT_BYTES - toolRpcEnvelopeAllowanceBytes
    const val maximumToolRpcResponseBytes: Int = maximumToolResultBytes + toolRpcEnvelopeAllowanceBytes
    const val maximumRuntimeConnections: Int = 32
    const val maximumWorkspaces: Int = 256
    const val maximumRegistryBytes: Int = 1_048_576
    const val maximumControlStateBytes: Int = 16_384
    const val maximumInventoryBytes: Long = ControlDistributionLimits.maximumPayloadBytes
    const val maximumEpochBytes: Int = 1_024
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

    val managementExchange: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(5_000)

    val workerControlHandshake: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(10_000)

    val serverShutdownGrace: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(500)

    val serverShutdown: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(2_000)

    val serverFailedStartupShutdown: ElapsedTimeLimitMillis
        get() = coordinatorDeadline(1_000)

    val declarations: List<ConfigurationOperationalLimit>
        get() =
            listOf(
                declaration(
                    "coordinator.message.maximum_bytes",
                    maximumMessageBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.REQUEST,
                    "maximumMessageBytes",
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
                    "coordinator.runtime.connections.maximum",
                    maximumRuntimeConnections.toLong(),
                    ConfigurationUnit.COUNT,
                    ConfigurationScope.INSTALLATION,
                    "maximumRuntimeConnections",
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
                    "coordinator.control.state.maximum_bytes",
                    maximumControlStateBytes.toLong(),
                    ConfigurationUnit.BYTES,
                    ConfigurationScope.INSTALLATION,
                    "maximumControlStateBytes",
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
                    "coordinator.management.exchange",
                    managementExchange.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "managementExchange",
                ),
                declaration(
                    "coordinator.worker.control_handshake",
                    workerControlHandshake.value,
                    ConfigurationUnit.MILLISECONDS,
                    ConfigurationScope.REQUEST,
                    "workerControlHandshake",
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
            )

    private fun declaration(
        key: String,
        value: Long,
        unit: ConfigurationUnit,
        scope: ConfigurationScope,
        property: String,
    ) = ConfigurationOperationalLimit(key, ":coordinator", value, unit, scope, "CoordinatorOperationalLimits.$property")
}

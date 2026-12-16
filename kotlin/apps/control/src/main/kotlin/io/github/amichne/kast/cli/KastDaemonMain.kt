package io.github.amichne.kast.cli

import io.github.amichne.kast.appserver.BrokerServerFailure
import io.github.amichne.kast.appserver.BrokerServerRun
import io.github.amichne.kast.appserver.BrokerServerRunner
import io.github.amichne.kast.appserver.InstalledBrokerServerRunner
import io.github.amichne.kast.appserver.PublicInvocations
import io.github.amichne.kast.cli.direct.InstalledClientContext
import io.github.amichne.kast.cli.direct.ManagedCoordinatorOperations
import io.github.amichne.kast.cli.publicshell.CoordinatorPublicInvocations
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import kotlin.system.exitProcess
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Private service entry point for the semantic coordinator; no command graph or host qualification runs here. */
object KastDaemonMain {
    @JvmStatic
    fun main(arguments: Array<String>) {
        if (arguments.toList() == listOf("--semantic")) return presentDaemonRun(runSemanticDaemon(System.getenv()))
        System.err.println(Json.encodeToString(DaemonBootstrapRejection(BrokerServerFailure.ARGUMENTS_REJECTED)))
        exitProcess(DAEMON_REJECTED_EXIT_CODE)
    }
}

internal fun presentDaemonRun(result: BrokerServerRun) {
    if (result is BrokerServerRun.Rejected) {
        System.err.println(Json.encodeToString(DaemonBootstrapRejection(result.failure)))
        exitProcess(DAEMON_REJECTED_EXIT_CODE)
    }
}

private fun runSemanticDaemon(environment: Map<String, String>): BrokerServerRun =
    when (val admitted = InstalledClientContext.current(environment)) {
        is Refinement.Rejected -> BrokerServerRun.Rejected(BrokerServerFailure.KAST_EXECUTABLE_REJECTED)
        is Refinement.Refined -> runSemanticCoordinator(admitted.value, admitted.value.installation, environment)
    }

/**
 * The one semantic coordinator composition. [root] owns the coordinator's state and publication; [context] is the
 * installation whose Hosts it manages. The native daemon passes the same path for both.
 */
internal fun runSemanticCoordinator(
    context: InstalledClientContext,
    root: Path,
    environment: Map<String, String>,
): BrokerServerRun {
    val home = Path.of(System.getProperty("user.home")).toRealPath()
    val semantic =
        environment +
            mapOf(
                "KAST_APP_SERVER_PUBLIC_ENDPOINT" to "private",
                "CODEX_HOME" to home.resolve(".codex").toString(),
            )
    return ManagedCoordinatorOperations(context).use {
        runDaemonBootstrap(
            emptyList(),
            semantic,
            InstalledBrokerServerRunner(
                InstallationLayout.of(root).payload.kast,
                home,
                semantic,
                requests = it,
                invocations = PublicInvocations(CoordinatorPublicInvocations(context.installation)),
            ),
        )
    }
}

/** Managed environment presence is an ingress check; the coordinator proves its exact ownership and readiness. */
internal fun runDaemonBootstrap(
    arguments: List<String>,
    environment: Map<String, String>,
    runner: BrokerServerRunner,
): BrokerServerRun =
    daemonIngressFailure(arguments, environment)?.let { BrokerServerRun.Rejected(it) } ?: runner.serve()

private fun daemonIngressFailure(arguments: List<String>, environment: Map<String, String>): BrokerServerFailure? =
    when {
        arguments.isNotEmpty() -> BrokerServerFailure.ARGUMENTS_REJECTED
        environment.containsKey("KAST_SAVED_CONFIGURATION_FAILURE") -> BrokerServerFailure.CONFIGURATION_REJECTED
        environment["BROKER_SERVICE_IDENTITY"].isNullOrBlank() ||
            environment["BROKER_READINESS_FILE"].isNullOrBlank() -> BrokerServerFailure.READINESS_REJECTED
        else -> null
    }

@Serializable private data class DaemonBootstrapRejection(val failure: BrokerServerFailure)

private const val DAEMON_REJECTED_EXIT_CODE = 64

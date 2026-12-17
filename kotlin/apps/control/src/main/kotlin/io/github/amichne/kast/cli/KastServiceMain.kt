package io.github.amichne.kast.cli

import io.github.amichne.kast.appserver.SemanticCoordinatorRetirement
import io.github.amichne.kast.appserver.retireFencedSemanticCoordinator
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import kotlin.system.exitProcess
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Private installation control entry point, independent of the public command graph. */
object KastServiceMain {
    @JvmStatic
    fun main(arguments: Array<String>) {
        when (selectServiceControl(arguments.toList())) {
            ServiceControlSelection.RETIRE_SEMANTIC -> retireSemanticOwner(requireFence = true)
            ServiceControlSelection.DISABLE ->
                if (!tryManagedHeadlessShutdown()) retireSemanticOwner(requireFence = false)
            ServiceControlSelection.REJECTED -> {
                System.err.println(
                    serviceControlJson.encodeToString<ServiceControlFailureDocument>(
                        ServiceControlFailureDocument.Arguments
                    )
                )
                exitProcess(SERVICE_CONTROL_REJECTED_EXIT_CODE)
            }
        }
    }
}

/** The installation lifecycle owns the only callers: upgrade retirement and container shutdown. */
internal enum class ServiceControlSelection {
    RETIRE_SEMANTIC,
    DISABLE,
    REJECTED,
}

internal fun selectServiceControl(arguments: List<String>): ServiceControlSelection =
    when (arguments) {
        listOf("retire-semantic") -> ServiceControlSelection.RETIRE_SEMANTIC
        listOf("disable") -> ServiceControlSelection.DISABLE
        else -> ServiceControlSelection.REJECTED
    }

@Serializable
internal sealed interface ServiceControlFailureDocument {
    @Serializable
    @SerialName("MANAGED_HEADLESS_SHUTDOWN_REJECTED")
    data class Headless(val failure: io.github.amichne.kast.cli.installation.ManagedHeadlessShutdownFailure) :
        ServiceControlFailureDocument

    @Serializable
    @SerialName("semantic_coordinator")
    data class SemanticCoordinator(val failure: SemanticCoordinatorRetirement) : ServiceControlFailureDocument

    @Serializable @SerialName("arguments") data object Arguments : ServiceControlFailureDocument
}

internal val serviceControlJson = Json { encodeDefaults = true }

private const val SERVICE_CONTROL_REJECTED_EXIT_CODE = 64

private fun retireSemanticOwner(requireFence: Boolean) {
    val retired =
        when (val installed = installedKastExecutable()) {
            is Refinement.Rejected -> SemanticCoordinatorRetirement.OWNERSHIP_UNPROVEN
            is Refinement.Refined ->
                runBlocking {
                    retireFencedSemanticCoordinator(
                        InstallationLayout.ofKastExecutable(installed.value).version.path,
                        Path.of(System.getProperty("user.home")),
                    )
                }
        }
    when (retired) {
        SemanticCoordinatorRetirement.ABSENT,
        SemanticCoordinatorRetirement.EXITED -> Unit
        SemanticCoordinatorRetirement.UNFENCED -> if (requireFence) semanticRetirementRejected(retired)
        SemanticCoordinatorRetirement.OWNERSHIP_UNPROVEN,
        SemanticCoordinatorRetirement.SHUTDOWN_UNOBSERVED,
        SemanticCoordinatorRetirement.EXIT_UNOBSERVED -> semanticRetirementRejected(retired)
    }
}

private fun semanticRetirementRejected(retired: SemanticCoordinatorRetirement): Nothing {
    System.err.println(
        serviceControlJson.encodeToString<ServiceControlFailureDocument>(
            ServiceControlFailureDocument.SemanticCoordinator(retired)
        )
    )
    exitProcess(SERVICE_CONTROL_REJECTED_EXIT_CODE)
}

private fun tryManagedHeadlessShutdown(): Boolean {
    if (System.getenv("KAST_MANAGED_HEADLESS_STATE") == null) return false
    val installed = installedKastExecutable()
    val outcome =
        if (installed is Refinement.Refined)
            io.github.amichne.kast.cli.installation.shutdownManagedHeadless(
                io.github.amichne.kast.cli.installation.ManagedHeadlessRoot.select(
                    InstallationLayout.ofKastExecutable(installed.value),
                    System.getenv("KAST_CONFIGURATION_FILE"),
                ),
                Path.of(System.getProperty("user.home")),
                Path.of(System.getenv("KAST_MANAGED_HEADLESS_STATE")),
            )
        else
            io.github.amichne.kast.cli.installation.ManagedHeadlessShutdownOutcome.Rejected(
                io.github.amichne.kast.cli.installation.ManagedHeadlessShutdownFailure.ADMISSION_REJECTED
            )
    if (outcome is io.github.amichne.kast.cli.installation.ManagedHeadlessShutdownOutcome.Rejected) {
        System.err.println(
            serviceControlJson.encodeToString<ServiceControlFailureDocument>(
                ServiceControlFailureDocument.Headless(outcome.failure)
            )
        )
        exitProcess(SERVICE_CONTROL_REJECTED_EXIT_CODE)
    }
    return true
}

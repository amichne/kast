package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.CoordinatedToolClient
import io.github.amichne.kast.cli.direct.InstalledClientBinding
import io.github.amichne.kast.cli.direct.InstalledToolAdmission
import io.github.amichne.kast.cli.direct.PreparedWorkspaceDocument
import io.github.amichne.kast.cli.projection.recovery
import io.github.amichne.kast.coordinator.DaemonOperationCall
import io.github.amichne.kast.coordinator.DaemonOperationClientRejection
import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.DaemonOperationResult
import io.github.amichne.kast.coordinator.RequestedRuntimeSettings
import io.github.amichne.kast.coordinator.diagnosticCode
import io.github.amichne.kast.distribution.cli.ContainerFailure
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationParameter
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.distribution.managed.InstalledWorkspaceConfigurationIngress
import io.github.amichne.kast.distribution.managed.WorkspaceConfigurationRejection
import io.github.amichne.kast.kernel.ElapsedTimeAllowance
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json

/** The binding is read only when a hook asks, because an explicit wait never does. */
internal fun installedSessionPreparation(): SessionPreparation {
    val environment = System.getenv()
    return SessionPreparation(
        trust = { root -> sessionTrust(InstalledClientBinding.current(environment), root) },
        start = { root -> eagerPreparation(InstalledClientBinding.current(environment), root) },
    )
}

internal fun prepareInstalledHook(
    root: CanonicalRoot,
    wait: HookWait,
    diagnostic: (String) -> Unit,
): Refinement<HookPreparation, HookPreparationFailure> =
    when (val installed = InstalledClientBinding.current(System.getenv())) {
        is Refinement.Rejected -> Refinement.Rejected(HookPreparationFailure.Installation(installed.failure))
        is Refinement.Refined -> prepareInstalledHook(root, wait, diagnostic, installed.value)
    }

internal fun prepareInstalledHook(
    root: CanonicalRoot,
    wait: HookWait,
    diagnostic: (String) -> Unit,
    installed: InstalledClientBinding,
    read: (CanonicalRoot, DaemonOperationCall, RequestedRuntimeSettings) -> DaemonOperationResult =
        CoordinatedToolClient(installed)::read,
): Refinement<HookPreparation, HookPreparationFailure> {
    when (installed.observe()) {
        InstalledToolAdmission.STOPPED -> return Refinement.Rejected(HookPreparationFailure.Stopped)
        InstalledToolAdmission.UNPROVEN -> return Refinement.Rejected(HookPreparationFailure.Unproven)
        InstalledToolAdmission.AVAILABLE -> Unit
    }
    val environment =
        when (wait) {
            HookWait.Background -> return Refinement.Rejected(HookPreparationFailure.Unproven)
            HookWait.Configured -> installed.environment
            is HookWait.Selected ->
                installed.environment +
                    (ConfigurationParameter.WORKSPACE_PREPARATION_WAIT.key to
                        (wait.allowance.protocolMillis()?.toString() ?: "indefinite"))
        }
    val configuration =
        when (
            val resolved =
                InstalledWorkspaceConfigurationIngress.resolve(installed.installation, root.path, environment)
        ) {
            is Refinement.Refined -> resolved.value
            is Refinement.Rejected -> return Refinement.Rejected(resolved.failure.hookFailure())
        }
    val settings = RequestedRuntimeSettings.fromConfiguration(environment, configuration)
    val reply = read(root, DaemonOperationCall.PrepareWorkspace, settings)
    return when (reply) {
        is DaemonOperationResult.Rejected -> Refinement.Rejected(reply.failure.hookFailure(diagnostic))
        is DaemonOperationResult.Complete ->
            if (ready(reply)) {
                val policy = configuration.workspacePreparationWait.hookDocument()
                diagnostic(preparationJson.encodeToString(policy))
                Refinement.Refined(HookPreparation.Ready(policy))
            } else Refinement.Rejected(HookPreparationFailure.Unproven)
        is DaemonOperationResult.Qualified,
        is DaemonOperationResult.OperationRejected,
        is DaemonOperationResult.Hosted -> Refinement.Rejected(HookPreparationFailure.Unproven)
    }
}

private fun ready(reply: DaemonOperationResult.Complete): Boolean =
    try {
        preparationJson.decodeFromString<PreparedWorkspaceDocument>(reply.document.value).ready
    } catch (_: SerializationException) {
        false
    }

private fun WorkspaceConfigurationRejection.hookFailure(): HookPreparationFailure =
    when (this) {
        is WorkspaceConfigurationRejection.Configuration ->
            HookPreparationFailure.Configuration(rejection.key, rejection.reason)
        is WorkspaceConfigurationRejection.Source ->
            HookPreparationFailure.Managed(ContainerFailure.INVALID_CONFIGURATION)
    }

private fun DaemonOperationClientRejection.hookFailure(diagnostic: (String) -> Unit): HookPreparationFailure =
    when (this) {
        is DaemonOperationClientRejection.Server ->
            when (val reason = failure) {
                is DaemonOperationFailure.ManagedWorkspace ->
                    if (reason.conflict == null) HookPreparationFailure.Managed(reason.reason)
                    else HookPreparationFailure.Native(reason)
                is DaemonOperationFailure.Host,
                is DaemonOperationFailure.Input,
                is DaemonOperationFailure.Preparation,
                is DaemonOperationFailure.Protocol,
                is DaemonOperationFailure.Root,
                is DaemonOperationFailure.Workspace -> HookPreparationFailure.Native(reason)
            }
        is DaemonOperationClientRejection.Startup -> {
            diagnostic(preparationJson.encodeToString(HookStartupRejectionDiagnostic(diagnosticCode(), recovery())))
            HookPreparationFailure.Unproven
        }
        is DaemonOperationClientRejection.Command,
        is DaemonOperationClientRejection.Coordinator,
        is DaemonOperationClientRejection.Transport -> HookPreparationFailure.Unproven
    }

@Serializable
private data class HookStartupRejectionDiagnostic(
    val reason: String,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER) val next: String? = null,
    @Required val type: String = "coordinator_startup_rejected",
)

private val preparationJson = Json { encodeDefaults = true }

private fun ElapsedTimeAllowance.hookDocument(): HookWaitDocument =
    when (this) {
        is ElapsedTimeAllowance.Bounded -> HookWaitDocument(HookWaitMode.BOUNDED, limit.value)
        ElapsedTimeAllowance.Unlimited -> HookWaitDocument(HookWaitMode.INDEFINITE, null)
    }

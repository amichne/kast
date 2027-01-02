package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.coordinator.DaemonOperationFailure
import io.github.amichne.kast.coordinator.DaemonOperationInputFailure
import io.github.amichne.kast.coordinator.DaemonOperationProtocolFailure
import io.github.amichne.kast.coordinator.DaemonRuntimeSettingConflict
import io.github.amichne.kast.coordinator.DaemonRuntimeSettingsFailure
import io.github.amichne.kast.coordinator.ide.HostFailure
import io.github.amichne.kast.coordinator.ide.HostIncarnationFailure
import io.github.amichne.kast.coordinator.query.PublicToolParameter
import io.github.amichne.kast.coordinator.query.PublicToolRule
import io.github.amichne.kast.coordinator.runtime.WorkspaceDemandCause
import io.github.amichne.kast.coordinator.runtime.WorkspacePreparationFailure
import io.github.amichne.kast.distribution.contract.ContainerFailure
import io.github.amichne.kast.distribution.contract.HostSettingDifference
import io.github.amichne.kast.distribution.contract.HostSettingsComparison
import io.github.amichne.kast.distribution.contract.WorkspaceConfigurationConflict
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationFailure
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationParameter
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSource
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.distribution.managed.CanonicalRootFailure
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import io.github.amichne.kast.protocol.contract.GradleJvmRejection
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.SourceReadAnchorDocumentFailure
import io.github.amichne.kast.protocol.contract.WorkspaceInspectionReadinessReason
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** [publicFailure] converts each [DaemonOperationFailure] to its public form without changing the daemon protocol. */
@Serializable
internal sealed interface PublicPreparationFailure {
    @Serializable
    @SerialName("PROTOCOL")
    data class Protocol(val reason: DaemonOperationProtocolFailure) : PublicPreparationFailure

    @Serializable @SerialName("ROOT") data class Root(val reason: CanonicalRootFailure) : PublicPreparationFailure

    @Serializable @SerialName("INPUT") data class Input(val reason: PublicInputFailure) : PublicPreparationFailure

    @Serializable
    @SerialName("PREPARATION")
    data class Preparation(val reason: WorkspacePreparationFailure) : PublicPreparationFailure

    @Serializable
    @SerialName("WORKSPACE")
    data class Workspace(val id: String, val cause: PublicDemandCause) : PublicPreparationFailure

    @Serializable
    @SerialName("MANAGED_WORKSPACE")
    data class ManagedWorkspace(val reason: ContainerFailure, val conflict: PublicConfigurationConflict? = null) :
        PublicPreparationFailure

    @Serializable @SerialName("HOST") data class Host(val reason: HostFailure) : PublicPreparationFailure
}

@Serializable
internal sealed interface PublicInputFailure {
    @Serializable @SerialName("SCHEMA_MISMATCH") data object SchemaMismatch : PublicInputFailure

    @Serializable @SerialName("SCHEMA_REJECTED") data object SchemaRejected : PublicInputFailure

    @Serializable @SerialName("SYNTAX_REJECTED") data object SyntaxRejected : PublicInputFailure

    @Serializable
    @SerialName("PARAMETER")
    data class Parameter(val parameter: PublicToolParameter, val rule: PublicToolRule) : PublicInputFailure

    @Serializable
    @SerialName("SOURCE_ANCHOR")
    data class SourceAnchor(val cause: SourceReadAnchorDocumentFailure) : PublicInputFailure

    @Serializable
    @SerialName("RUNTIME_SETTINGS")
    data class RuntimeSettings(val reason: PublicRuntimeSettingsFailure) : PublicInputFailure
}

@Serializable
internal sealed interface PublicRuntimeSettingsFailure {
    @Serializable @SerialName("CAPACITY_EXCEEDED") data object CapacityExceeded : PublicRuntimeSettingsFailure

    @Serializable
    @SerialName("NOT_GOVERNED")
    data class NotGoverned(val parameter: ConfigurationParameter) : PublicRuntimeSettingsFailure

    @Serializable
    @SerialName("CONFIGURATION")
    data class Configuration(val key: String, val reason: ConfigurationFailure) : PublicRuntimeSettingsFailure

    @Serializable
    @SerialName("CONFLICT")
    data class Conflict(val conflicts: List<DaemonRuntimeSettingConflict>) : PublicRuntimeSettingsFailure
}

@Serializable
internal sealed interface PublicDemandCause {
    @Serializable
    @SerialName("PREPARATION")
    data class Preparation(
        val failure: WorkspacePreparationFailure,
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("waiting_for")
        val waitingFor: WorkspaceInspectionReadinessReason? = null,
    ) : PublicDemandCause

    @Serializable
    @SerialName("LIFECYCLE")
    data class Lifecycle(
        val reason: IdeLifecycleFailure,
        @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("gradle_jvm") val gradleJvm: GradleJvmRejection? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("gradle_import")
        val gradleImport: GradleImportRejection? = null,
        @EncodeDefault(EncodeDefault.Mode.NEVER)
        @SerialName("waiting_for")
        val waitingFor: WorkspaceInspectionReadinessReason? = null,
    ) : PublicDemandCause

    @Serializable @SerialName("HOST_CHANGED") data object HostChanged : PublicDemandCause

    @Serializable
    @SerialName("HOST_INCARNATION")
    data class HostIncarnation(val reason: HostIncarnationFailure) : PublicDemandCause
}

/** The public spelling of a [WorkspaceConfigurationConflict]. Its discriminators already take the public spelling. */
@Serializable
internal sealed interface PublicConfigurationConflict {
    @Serializable
    @SerialName("DEPENDENCY_SHARING")
    data class DependencySharing(
        val recorded: WorkspaceDependencySharing,
        val requested: WorkspaceDependencySharing,
        val source: ConfigurationSource,
        val location: String,
        val workspace: String,
        @Required val key: String,
    ) : PublicConfigurationConflict

    @Serializable
    @SerialName("GRADLE_HOME")
    data class GradleHome(
        val recorded: String,
        val requested: String,
        val source: ConfigurationSource,
        val location: String,
        val workspace: String,
        @Required val key: String,
    ) : PublicConfigurationConflict

    @Serializable
    @SerialName("GRADLE_IMPORT_SELECTION")
    data class GradleSelection(
        @SerialName("requested_names") val requestedNames: List<String>,
        @SerialName("selected_names") val selectedNames: List<String>,
        val source: ConfigurationSource,
    ) : PublicConfigurationConflict

    @Serializable
    @SerialName("HOST_SETTINGS")
    data class HostSettings(
        val stage: HostSettingsComparison,
        val differences: List<String>,
        val workspace: String,
        @Required val values: List<HostSettingDifference>,
    ) : PublicConfigurationConflict
}

internal fun DaemonOperationFailure.publicFailure(): PublicPreparationFailure =
    when (this) {
        is DaemonOperationFailure.Protocol -> PublicPreparationFailure.Protocol(reason)
        is DaemonOperationFailure.Root -> PublicPreparationFailure.Root(reason)
        is DaemonOperationFailure.Input -> PublicPreparationFailure.Input(reason.publicFailure())
        is DaemonOperationFailure.Preparation -> PublicPreparationFailure.Preparation(reason)
        is DaemonOperationFailure.Workspace -> PublicPreparationFailure.Workspace(id, cause.publicCause())
        is DaemonOperationFailure.ManagedWorkspace ->
            PublicPreparationFailure.ManagedWorkspace(reason, conflict?.publicConflict())
        is DaemonOperationFailure.Host -> PublicPreparationFailure.Host(reason)
    }

private fun DaemonOperationInputFailure.publicFailure(): PublicInputFailure =
    when (this) {
        DaemonOperationInputFailure.SchemaMismatch -> PublicInputFailure.SchemaMismatch
        DaemonOperationInputFailure.SchemaRejected -> PublicInputFailure.SchemaRejected
        DaemonOperationInputFailure.SyntaxRejected -> PublicInputFailure.SyntaxRejected
        is DaemonOperationInputFailure.Parameter -> PublicInputFailure.Parameter(parameter, rule)
        is DaemonOperationInputFailure.SourceAnchor -> PublicInputFailure.SourceAnchor(cause)
        is DaemonOperationInputFailure.RuntimeSettings -> PublicInputFailure.RuntimeSettings(reason.publicFailure())
    }

private fun DaemonRuntimeSettingsFailure.publicFailure(): PublicRuntimeSettingsFailure =
    when (this) {
        DaemonRuntimeSettingsFailure.CapacityExceeded -> PublicRuntimeSettingsFailure.CapacityExceeded
        is DaemonRuntimeSettingsFailure.NotGoverned -> PublicRuntimeSettingsFailure.NotGoverned(parameter)
        is DaemonRuntimeSettingsFailure.Configuration -> PublicRuntimeSettingsFailure.Configuration(key, reason)
        is DaemonRuntimeSettingsFailure.Conflict -> PublicRuntimeSettingsFailure.Conflict(conflicts)
    }

private fun WorkspaceDemandCause.publicCause(): PublicDemandCause =
    when (this) {
        is WorkspaceDemandCause.Preparation -> PublicDemandCause.Preparation(failure, waitingFor)
        is WorkspaceDemandCause.Lifecycle ->
            PublicDemandCause.Lifecycle(
                reason = reason,
                gradleJvm = gradleJvm,
                gradleImport = gradleImport,
                waitingFor = waitingFor,
            )
        WorkspaceDemandCause.HostChanged -> PublicDemandCause.HostChanged
        is WorkspaceDemandCause.HostIncarnation -> PublicDemandCause.HostIncarnation(reason)
    }

internal fun WorkspaceConfigurationConflict.publicConflict(): PublicConfigurationConflict =
    when (this) {
        is WorkspaceConfigurationConflict.DependencySharing ->
            PublicConfigurationConflict.DependencySharing(recorded, requested, source, location, workspace, key)
        is WorkspaceConfigurationConflict.GradleHome ->
            PublicConfigurationConflict.GradleHome(recorded, requested, source, location, workspace, key)
        is WorkspaceConfigurationConflict.GradleSelection ->
            PublicConfigurationConflict.GradleSelection(requestedNames, selectedNames, source)
        is WorkspaceConfigurationConflict.HostSettings ->
            PublicConfigurationConflict.HostSettings(stage, differences, workspace, values)
    }

package io.github.amichne.kast.distribution.contract

import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSource
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import kotlinx.serialization.Required
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

sealed interface WorkspaceAdmissionFailure

/** A request conflict carries only public settings or names of the inputs that differ. */
@Serializable
sealed interface WorkspaceConfigurationConflict : WorkspaceAdmissionFailure {
    /**
     * A request asks an existing workspace for another value than the one fixed at its creation. No restart applies the
     * requested value, so recovery names the setting to change.
     */
    @Serializable
    sealed interface CreationSetting : WorkspaceConfigurationConflict {
        val key: String
        val source: ConfigurationSource
        val location: String
        val workspace: String

        fun recordedValue(): String =
            when (this) {
                is DependencySharing -> recorded.name
                is GradleHome -> recorded
            }

        fun requestedValue(): String =
            when (this) {
                is DependencySharing -> requested.name
                is GradleHome -> requested
            }
    }

    @Serializable
    @SerialName("DEPENDENCY_SHARING")
    data class DependencySharing(
        val recorded: WorkspaceDependencySharing,
        val requested: WorkspaceDependencySharing,
        override val source: ConfigurationSource,
        override val location: String,
        override val workspace: String,
        @Required override val key: String = "KAST_WORKSPACE_DEPENDENCY_SHARING",
    ) : CreationSetting

    /** [recorded] and [requested] are physical directories. A requested directory that is absent keeps its spelling. */
    @Serializable
    @SerialName("GRADLE_HOME")
    data class GradleHome(
        val recorded: String,
        val requested: String,
        override val source: ConfigurationSource,
        override val location: String,
        override val workspace: String,
        @Required override val key: String = "GRADLE_USER_HOME",
    ) : CreationSetting

    @Serializable
    @SerialName("GRADLE_IMPORT_SELECTION")
    data class GradleSelection(
        val requestedNames: List<String>,
        val selectedNames: List<String>,
        val source: ConfigurationSource,
    ) : WorkspaceConfigurationConflict

    /**
     * A Host keeps the settings it started with. [differences] names every changed input; [values] repeats only the
     * public settings among them, so a caller sees both sides without reading a secret or a private path.
     */
    @Serializable
    @SerialName("HOST_SETTINGS")
    data class HostSettings(
        val stage: HostSettingsComparison,
        val differences: List<String>,
        val workspace: String,
        @Required val values: List<HostSettingDifference> = emptyList(),
    ) : WorkspaceConfigurationConflict

    fun recovery(): String =
        when (this) {
            is CreationSetting ->
                "Remove the explicit $key setting at $location or set it to ${recordedValue()} to reuse this workspace."
            is GradleSelection ->
                "Use the saved Gradle import selection in the caller environment and retry the request."
            is HostSettings -> {
                val stop = "kast stop --workspace ${shellArgument(workspace)}"
                when (stage) {
                    HostSettingsComparison.PREPARING ->
                        "The Host is still starting with the prepared values. Retry with those values, or wait for " +
                            "preparation, run `$stop`, and retry to start it with the requested values."
                    HostSettingsComparison.PREPARED ->
                        "The running Host keeps the prepared values. Run `$stop` and retry to start it with the " +
                            "requested values, or restore the prepared values."
                }
            }
        }
}

/** One changed public Host setting. A side that does not set the key is null. */
@Serializable data class HostSettingDifference(val key: String, val prepared: String?, val requested: String?)

private val plainShellArgument = Regex("[A-Za-z0-9_./:@%+=-]+")

/** Quotes one word so a recovery command pastes into a POSIX shell unchanged. */
fun shellArgument(value: String): String =
    if (plainShellArgument.matches(value)) value else "'" + value.replace("'", "'\\''") + "'"

@Serializable
enum class HostSettingsComparison {
    PREPARING,
    PREPARED,
}

package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.WorkspaceConfigurationConflict.CreationSetting
import io.github.amichne.kast.distribution.contract.WorkspaceConfigurationConflict.DependencySharing
import io.github.amichne.kast.distribution.contract.WorkspaceConfigurationConflict.GradleHome
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationParameter
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationPathSelection
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSource
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.distribution.managed.InstalledWorkspaceConfigurationIngress
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path

/**
 * Admits a request against the settings that creation fixed for [workspace]. An omitted setting selects the recorded
 * value. A stated setting must equal it, because no Host start applies another value to an existing workspace.
 */
internal fun admitWorkspaceCreationSettings(
    installation: Path,
    workspace: AdmittedWorkspace,
    configuration: ResolvedKastConfiguration,
    environment: Map<String, String>,
): Refinement<WorkspaceDependencySharing, CreationSetting> =
    when (val sharing = admitWorkspaceSharing(installation, workspace, configuration, environment)) {
        is Refinement.Rejected -> sharing
        is Refinement.Refined ->
            when (val gradle = admitWorkspaceGradleHome(installation, workspace, configuration, environment)) {
                is Refinement.Rejected -> gradle
                is Refinement.Refined -> sharing
            }
    }

internal fun admitWorkspaceSharing(
    installation: Path,
    workspace: AdmittedWorkspace,
    configuration: ResolvedKastConfiguration,
    environment: Map<String, String>,
): Refinement<WorkspaceDependencySharing, DependencySharing> {
    val policy = configuration.dependencySharingFor(workspace.dependencySharing)
    if (policy == workspace.dependencySharing) return Refinement.Refined(policy)
    val source = configuration.sourceOf(ConfigurationParameter.WORKSPACE_DEPENDENCY_SHARING)
    return Refinement.Rejected(
        DependencySharing(
            workspace.dependencySharing,
            policy,
            source,
            source.location(installation, workspace.workspace, environment),
            workspace.workspace.toString(),
        )
    )
}

private fun admitWorkspaceGradleHome(
    installation: Path,
    workspace: AdmittedWorkspace,
    configuration: ResolvedKastConfiguration,
    environment: Map<String, String>,
): Refinement<Path, GradleHome> =
    when (val selection = configuration.gradleUserHome) {
        ConfigurationPathSelection.OwnerDefault -> Refinement.Refined(workspace.gradleHome)
        is ConfigurationPathSelection.Selected -> {
            val requested = selection.physicalGradleHome()
            if (requested == workspace.gradleHome) Refinement.Refined(requested)
            else {
                val source = configuration.sourceOf(ConfigurationParameter.GRADLE_USER_HOME)
                Refinement.Rejected(
                    GradleHome(
                        workspace.gradleHome.toString(),
                        requested.toString(),
                        source,
                        source.location(installation, workspace.workspace, environment),
                        workspace.workspace.toString(),
                    )
                )
            }
        }
    }

/** Two spellings of one directory give one path. An absent directory has no physical path and keeps its spelling. */
internal fun ConfigurationPathSelection.Selected.physicalGradleHome(): Path =
    if (Files.isDirectory(path)) path.toRealPath() else path

/** Where a user changes the setting: the saved file that holds it, or the name of a source that is not a file. */
private fun ConfigurationSource.location(
    installation: Path,
    workspace: Path,
    environment: Map<String, String>,
): String =
    when (this) {
        ConfigurationSource.SAVED_WORKSPACE ->
            InstalledWorkspaceConfigurationIngress.workspaceFile(installation, workspace).toString()
        ConfigurationSource.SAVED_INSTALLATION ->
            environment[ConfigurationParameter.CONFIGURATION_FILE.key]
                ?: InstallationLayout.of(installation).configuration.environment.toString()
        ConfigurationSource.COMMAND_LINE,
        ConfigurationSource.PROCESS_ENVIRONMENT,
        ConfigurationSource.DEFAULT,
        ConfigurationSource.JVM_PROPERTY -> name
    }

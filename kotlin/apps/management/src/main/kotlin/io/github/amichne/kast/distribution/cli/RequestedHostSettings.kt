package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.ConfigurationPathSelection
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironment.Companion.GRADLE_HOME_VARIABLE
import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironmentIdentity
import java.nio.file.Files
import java.nio.file.Path

/**
 * The Host inputs that one request asks for. Equal settings may share one running Host.
 *
 * The Gradle home in [environment] is the physical directory that the request selects, or the home that the workspace
 * records when the request selects none. [delegated] excludes it, so one difference appears once and by name.
 */
data class RequestedHostSettings(
    val environment: Map<String, String>,
    val delegated: GradleImportEnvironmentIdentity,
)

internal fun ResolvedKastConfiguration.requestedHost(
    environment: Map<String, String>,
    recordedGradleHome: Path,
): RequestedHostSettings {
    val delegated = gradleImportEnvironment.withoutGradleHome()
    val names = delegated.evidence.map { it.name.value }.toSet()
    val gradleHome = requestedGradleHome(recordedGradleHome).toString()
    return RequestedHostSettings(
        environment.filterKeys { it !in names } + (GRADLE_HOME_VARIABLE to gradleHome),
        delegated.identity,
    )
}

/** A missing directory has no physical path, so it keeps the stated one and differs from every recorded home. */
private fun ResolvedKastConfiguration.requestedGradleHome(recorded: Path): Path =
    when (val selected = gradleUserHome) {
        ConfigurationPathSelection.OwnerDefault -> recorded
        is ConfigurationPathSelection.Selected ->
            if (Files.isDirectory(selected.path)) selected.path.toRealPath() else selected.path
    }

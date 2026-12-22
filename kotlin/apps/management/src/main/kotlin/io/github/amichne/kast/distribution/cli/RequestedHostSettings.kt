package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.distribution.contract.gradle.GradleImportEnvironmentIdentity

/**
 * The Host inputs that one admitted request asks for. Equal settings may share one running Host.
 *
 * The Gradle home in [environment] is the one that the workspace records, because admission rejects every other home.
 * [delegated] excludes it, so a request that states the recorded home equals a request that omits it.
 */
data class RequestedHostSettings(
    val environment: Map<String, String>,
    val delegated: GradleImportEnvironmentIdentity,
)

/** [environment] is the Host environment of one admitted workspace. */
internal fun ResolvedKastConfiguration.requestedHost(environment: Map<String, String>): RequestedHostSettings {
    val delegated = gradleImportEnvironment.withoutGradleHome()
    val names = delegated.evidence.map { it.name.value }.toSet()
    return RequestedHostSettings(environment.filterKeys { it !in names }, delegated.identity)
}

package io.github.amichne.kast.distribution.managed

import kotlinx.serialization.Serializable

/**
 * Explicit creation-time choice; absence in older installations retains the private default. [javaHome] names the
 * shared JBR copy for Gradle and the project SDK; null means the Host's own JBR.
 */
@Serializable
data class ManagedHeadlessGradleHome(
    val path: String,
    val sharedDependencies: Boolean = false,
    val javaHome: String? = null,
) {
    companion object {
        const val READ_ONLY_DIRECTORY = "kast-read-only"
    }
}

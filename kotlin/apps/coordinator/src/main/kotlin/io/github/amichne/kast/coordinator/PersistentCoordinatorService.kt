package io.github.amichne.kast.coordinator

import io.github.amichne.kast.distribution.contract.configuration.ConfigurationChild
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationPathSelection
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSources
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

internal const val COORDINATOR_VERSION = "0.7.0"

internal sealed interface PersistentCoordinatorServiceAdmission {
    data object Ready : PersistentCoordinatorServiceAdmission

    data class Rejected(val failure: PersistentCoordinatorServiceFailure) : PersistentCoordinatorServiceAdmission
}

@JvmInline
internal value class CoordinatorServiceIdentity private constructor(val value: String) {
    companion object {
        internal fun admit(raw: String): CoordinatorServiceIdentity? =
            raw.takeIf(IDENTITY::matches)?.let(::CoordinatorServiceIdentity)

        private val IDENTITY = Regex("sha256:[0-9a-f]{64}")
    }
}

@JvmInline
value class CoordinatorJvmUserHomeOption private constructor(val value: String) {
    companion object {
        fun from(userHome: Path): Refinement<CoordinatorJvmUserHomeOption, CoordinatorJvmUserHomeOptionFailure> {
            if (!userHome.isAbsolute || userHome.normalize() != userHome)
                return Refinement.Rejected(CoordinatorJvmUserHomeOptionFailure.INVALID_VALUE)
            val raw = userHome.toString()
            if (raw.any { character -> character == '\n' || character == '\r' || character == '\u0000' }) {
                return Refinement.Rejected(CoordinatorJvmUserHomeOptionFailure.INVALID_VALUE)
            }
            val quoted = raw.replace("\\", "\\\\").replace("\"", "\\\"")
            return Refinement.Refined(CoordinatorJvmUserHomeOption("-Duser.home=\"$quoted\""))
        }
    }
}

enum class CoordinatorJvmUserHomeOptionFailure {
    INVALID_VALUE
}

internal enum class CoordinatorChildEnvironmentFailure {
    INVALID_VALUE
}

/** Exact admitted runtime configuration forwarded across launchd's empty environment. */
internal class CoordinatorChildEnvironment
private constructor(
    val assignments: List<String>,
    val identityValue: String,
) {

    companion object {
        internal fun admit(
            environment: Map<String, String>
        ): Refinement<CoordinatorChildEnvironment, CoordinatorChildEnvironmentFailure> {
            val configuration =
                when (val resolution = ResolvedKastConfiguration.resolve(ConfigurationSources(environment))) {
                    is Refinement.Refined -> resolution.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(CoordinatorChildEnvironmentFailure.INVALID_VALUE)
                }
            return admit(configuration)
        }

        internal fun admit(
            configuration: ResolvedKastConfiguration
        ): Refinement<CoordinatorChildEnvironment, CoordinatorChildEnvironmentFailure> {
            val assignments =
                configuration.childEnvironment(ConfigurationChild.COORDINATOR).toSortedMap().map { (name, value) ->
                    if (
                        value.length > MAXIMUM_CHILD_ENVIRONMENT_VALUE_CHARACTERS ||
                            value.any { it == '\n' || it == '\r' || it == '\u0000' }
                    ) {
                        return Refinement.Rejected(CoordinatorChildEnvironmentFailure.INVALID_VALUE)
                    }
                    "$name=$value"
                }
            val identity =
                configuration.childIdentityInputs(ConfigurationChild.COORDINATOR).toSortedMap().entries.joinToString(
                    "\n"
                ) { (key, value) ->
                    "$key=$value"
                }
            return Refinement.Refined(CoordinatorChildEnvironment(assignments, identity))
        }

        private const val MAXIMUM_CHILD_ENVIRONMENT_VALUE_CHARACTERS = 32 * 1_024
    }
}

internal sealed interface CoordinatorServiceLaunchCommandResolution {
    data class Resolved(val command: CoordinatorServiceLaunchCommand) : CoordinatorServiceLaunchCommandResolution

    data class Rejected(val failure: PersistentCoordinatorServiceFailure) : CoordinatorServiceLaunchCommandResolution
}

/** The installed coordinator's admitted runtime and its installation-owned readiness record and endpoint. */
internal class CoordinatorServiceLaunchCommand
private constructor(
    val kast: Path,
    val userHome: Path,
    val javaHome: Path,
    val javaExecutable: Path,
    val readinessFile: Path,
    val publicEndpoint: CoordinatorPublicEndpoint,
    val configuration: ResolvedKastConfiguration,
) {
    val publicSocket: Path
        get() = publicEndpoint.path

    companion object {
        fun resolveCoordinator(
            kastCandidate: Path,
            userHomeCandidate: Path,
            environment: Map<String, String>,
        ): CoordinatorServiceLaunchCommandResolution = resolve(kastCandidate, userHomeCandidate, environment)

        fun resolve(
            kastCandidate: Path,
            userHomeCandidate: Path,
            environment: Map<String, String>,
            javaHomeCandidate: Path? = null,
        ): CoordinatorServiceLaunchCommandResolution {
            val kast =
                regularExecutable(kastCandidate, CoordinatorSymbolicLinkPolicy.EXACT_PATH)
                    ?: return rejected(PersistentCoordinatorServiceFailure.KAST_EXECUTABLE_UNAVAILABLE)
            val userHome =
                canonicalDirectory(userHomeCandidate)
                    ?: return rejected(PersistentCoordinatorServiceFailure.USER_HOME_REJECTED)
            if (CoordinatorJvmUserHomeOption.from(userHome) is Refinement.Rejected)
                return rejected(PersistentCoordinatorServiceFailure.USER_HOME_REJECTED)
            val configuration =
                when (val admission = InstalledCoordinatorConfigurationIngress.admit(environment)) {
                    is Refinement.Refined -> admission.value
                    is Refinement.Rejected ->
                        return rejected(PersistentCoordinatorServiceFailure.CONFIGURATION_REJECTED)
                }
            val selectedJavaHome =
                javaHomeCandidate
                    ?: when (val idea = configuration.selectedIdeHome) {
                        is ConfigurationPathSelection.Selected -> idea.path.resolve("jbr/Contents/Home")
                        ConfigurationPathSelection.OwnerDefault ->
                            return rejected(PersistentCoordinatorServiceFailure.JAVA_RUNTIME_UNAVAILABLE)
                    }
            val javaHome =
                canonicalDirectoryTarget(selectedJavaHome)
                    ?: return rejected(PersistentCoordinatorServiceFailure.JAVA_RUNTIME_UNAVAILABLE)
            val javaExecutable =
                regularExecutable(
                    javaHome.resolve("bin/java"),
                    CoordinatorSymbolicLinkPolicy.CANONICAL_TARGET,
                ) ?: return rejected(PersistentCoordinatorServiceFailure.JAVA_RUNTIME_UNAVAILABLE)
            val runtime =
                when (val admitted = CoordinatorJavaRuntime.admit(javaHome, javaExecutable)) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> return rejected(admitted.failure)
                }
            val installation = CoordinatorInstallationLayout.from(kast)
            return CoordinatorServiceLaunchCommandResolution.Resolved(
                CoordinatorServiceLaunchCommand(
                    kast,
                    userHome,
                    runtime.home,
                    runtime.executable,
                    installation.readiness,
                    CoordinatorPublicEndpoint(installation),
                    configuration,
                )
            )
        }

        private fun regularExecutable(
            candidate: Path,
            symbolicLinkPolicy: CoordinatorSymbolicLinkPolicy,
        ): Path? {
            if (!candidate.isAbsolute || candidate.normalize() != candidate) return null
            if (symbolicLinkPolicy == CoordinatorSymbolicLinkPolicy.EXACT_PATH && Files.isSymbolicLink(candidate))
                return null
            val canonical =
                try {
                    candidate.toRealPath()
                } catch (_: IOException) {
                    return null
                } catch (_: SecurityException) {
                    return null
                }
            if (!Files.isRegularFile(canonical, LinkOption.NOFOLLOW_LINKS)) return null
            return canonical.takeIf(Files::isExecutable)
        }

        private fun canonicalDirectory(candidate: Path): Path? =
            try {
                candidate.toRealPath().takeIf { path ->
                    path == candidate && Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)
                }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }

        private fun canonicalDirectoryTarget(candidate: Path): Path? =
            try {
                candidate.toRealPath().takeIf { path -> Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS) }
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }

        private fun rejected(
            failure: PersistentCoordinatorServiceFailure
        ): CoordinatorServiceLaunchCommandResolution.Rejected =
            CoordinatorServiceLaunchCommandResolution.Rejected(failure)
    }
}

private enum class CoordinatorSymbolicLinkPolicy {
    EXACT_PATH,
    CANONICAL_TARGET,
}

/** The platform supervisor that starts the semantic coordinator. */
internal fun interface PersistentCoordinatorServiceHost {
    fun submitSemantic(command: SemanticServiceLaunch): Refinement<Unit, PersistentCoordinatorServiceFailure>
}

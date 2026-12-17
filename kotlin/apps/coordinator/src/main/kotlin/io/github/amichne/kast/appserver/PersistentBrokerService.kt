package io.github.amichne.kast.appserver

import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationChild
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationPathSelection
import io.github.amichne.kast.distribution.contract.configuration.ConfigurationSources
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

internal const val VENDORED_BROKER_VERSION = "0.7.0"

internal sealed interface PersistentBrokerServiceAdmission {
    data object Ready : PersistentBrokerServiceAdmission

    data class Rejected(val failure: PersistentBrokerServiceFailure) : PersistentBrokerServiceAdmission
}

@JvmInline
internal value class BrokerServiceIdentity private constructor(val value: String) {
    companion object {
        internal fun admit(raw: String): BrokerServiceIdentity? =
            raw.takeIf(IDENTITY::matches)?.let(::BrokerServiceIdentity)

        private val IDENTITY = Regex("sha256:[0-9a-f]{64}")
    }
}

@JvmInline
value class BrokerJvmUserHomeOption private constructor(val value: String) {
    companion object {
        fun from(userHome: Path): Refinement<BrokerJvmUserHomeOption, BrokerJvmUserHomeOptionFailure> {
            if (!userHome.isAbsolute || userHome.normalize() != userHome)
                return Refinement.Rejected(BrokerJvmUserHomeOptionFailure.INVALID_VALUE)
            val raw = userHome.toString()
            if (raw.any { character -> character == '\n' || character == '\r' || character == '\u0000' }) {
                return Refinement.Rejected(BrokerJvmUserHomeOptionFailure.INVALID_VALUE)
            }
            val quoted = raw.replace("\\", "\\\\").replace("\"", "\\\"")
            return Refinement.Refined(BrokerJvmUserHomeOption("-Duser.home=\"$quoted\""))
        }
    }
}

enum class BrokerJvmUserHomeOptionFailure {
    INVALID_VALUE
}

internal enum class BrokerChildEnvironmentFailure {
    INVALID_VALUE
}

/** Exact admitted runtime configuration forwarded across launchd's empty environment. */
internal class BrokerChildEnvironment
private constructor(
    val assignments: List<String>,
    val identityValue: String,
) {

    companion object {
        internal fun admit(
            environment: Map<String, String>
        ): Refinement<BrokerChildEnvironment, BrokerChildEnvironmentFailure> {
            val configuration =
                when (val resolution = ResolvedKastConfiguration.resolve(ConfigurationSources(environment))) {
                    is Refinement.Refined -> resolution.value
                    is Refinement.Rejected -> return Refinement.Rejected(BrokerChildEnvironmentFailure.INVALID_VALUE)
                }
            return admit(configuration)
        }

        internal fun admit(
            configuration: ResolvedKastConfiguration
        ): Refinement<BrokerChildEnvironment, BrokerChildEnvironmentFailure> {
            val assignments =
                configuration.childEnvironment(ConfigurationChild.BROKER).toSortedMap().map { (name, value) ->
                    if (
                        value.length > MAXIMUM_CHILD_ENVIRONMENT_VALUE_CHARACTERS ||
                            value.any { it == '\n' || it == '\r' || it == '\u0000' }
                    ) {
                        return Refinement.Rejected(BrokerChildEnvironmentFailure.INVALID_VALUE)
                    }
                    "$name=$value"
                }
            val identity =
                configuration.childIdentityInputs(ConfigurationChild.BROKER).toSortedMap().entries.joinToString("\n") {
                    (key, value) ->
                    "$key=$value"
                }
            return Refinement.Refined(BrokerChildEnvironment(assignments, identity))
        }

        private const val MAXIMUM_CHILD_ENVIRONMENT_VALUE_CHARACTERS = 32 * 1_024
    }
}

internal sealed interface BrokerServiceLaunchCommandResolution {
    data class Resolved(val command: BrokerServiceLaunchCommand) : BrokerServiceLaunchCommandResolution

    data class Rejected(val failure: PersistentBrokerServiceFailure) : BrokerServiceLaunchCommandResolution
}

/** The installed coordinator's admitted runtime and its installation-owned readiness record and endpoint. */
internal class BrokerServiceLaunchCommand
private constructor(
    val kast: Path,
    val userHome: Path,
    val javaHome: Path,
    val javaExecutable: Path,
    val readinessFile: Path,
    val publicEndpoint: BrokerPublicEndpoint,
    val configuration: ResolvedKastConfiguration,
) {
    val publicSocket: Path
        get() = publicEndpoint.path

    companion object {
        fun resolveCoordinator(
            kastCandidate: Path,
            userHomeCandidate: Path,
            environment: Map<String, String>,
        ): BrokerServiceLaunchCommandResolution = resolve(kastCandidate, userHomeCandidate, environment)

        fun resolve(
            kastCandidate: Path,
            userHomeCandidate: Path,
            environment: Map<String, String>,
            javaHomeCandidate: Path? = null,
        ): BrokerServiceLaunchCommandResolution {
            val kast =
                regularExecutable(kastCandidate, BrokerSymbolicLinkPolicy.EXACT_PATH)
                    ?: return rejected(PersistentBrokerServiceFailure.KAST_EXECUTABLE_UNAVAILABLE)
            val userHome =
                canonicalDirectory(userHomeCandidate)
                    ?: return rejected(PersistentBrokerServiceFailure.USER_HOME_REJECTED)
            if (BrokerJvmUserHomeOption.from(userHome) is Refinement.Rejected)
                return rejected(PersistentBrokerServiceFailure.USER_HOME_REJECTED)
            val configuration =
                when (val admission = InstalledBrokerConfigurationIngress.admit(environment)) {
                    is Refinement.Refined -> admission.value
                    is Refinement.Rejected -> return rejected(PersistentBrokerServiceFailure.CONFIGURATION_REJECTED)
                }
            val selectedJavaHome =
                javaHomeCandidate
                    ?: when (val idea = configuration.selectedIdeHome) {
                        is ConfigurationPathSelection.Selected -> idea.path.resolve("jbr/Contents/Home")
                        ConfigurationPathSelection.OwnerDefault ->
                            return rejected(PersistentBrokerServiceFailure.JAVA_RUNTIME_UNAVAILABLE)
                    }
            val javaHome =
                canonicalDirectoryTarget(selectedJavaHome)
                    ?: return rejected(PersistentBrokerServiceFailure.JAVA_RUNTIME_UNAVAILABLE)
            val javaExecutable =
                regularExecutable(
                    javaHome.resolve("bin/java"),
                    BrokerSymbolicLinkPolicy.CANONICAL_TARGET,
                ) ?: return rejected(PersistentBrokerServiceFailure.JAVA_RUNTIME_UNAVAILABLE)
            val runtime =
                when (val admitted = BrokerJavaRuntime.admit(javaHome, javaExecutable)) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> return rejected(admitted.failure)
                }
            val installation = BrokerInstallationLayout.from(kast)
            return BrokerServiceLaunchCommandResolution.Resolved(
                BrokerServiceLaunchCommand(
                    kast,
                    userHome,
                    runtime.home,
                    runtime.executable,
                    installation.readiness,
                    BrokerPublicEndpoint(installation),
                    configuration,
                )
            )
        }

        private fun regularExecutable(
            candidate: Path,
            symbolicLinkPolicy: BrokerSymbolicLinkPolicy,
        ): Path? {
            if (!candidate.isAbsolute || candidate.normalize() != candidate) return null
            if (symbolicLinkPolicy == BrokerSymbolicLinkPolicy.EXACT_PATH && Files.isSymbolicLink(candidate))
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

        private fun rejected(failure: PersistentBrokerServiceFailure): BrokerServiceLaunchCommandResolution.Rejected =
            BrokerServiceLaunchCommandResolution.Rejected(failure)
    }
}

private enum class BrokerSymbolicLinkPolicy {
    EXACT_PATH,
    CANONICAL_TARGET,
}

/** The platform supervisor that starts the semantic coordinator. */
internal fun interface PersistentBrokerServiceHost {
    fun submitSemantic(command: SemanticServiceLaunch): Refinement<Unit, PersistentBrokerServiceFailure>
}

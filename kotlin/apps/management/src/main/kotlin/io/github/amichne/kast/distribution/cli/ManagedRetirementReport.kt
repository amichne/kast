package io.github.amichne.kast.distribution.cli

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * A failure code that a service executable reports about itself, such as `HOST_NOT_SETTLED`. The service executable
 * owns the set, so retirement admits only the form of a code and carries it to the reader unchanged.
 */
@Serializable
@JvmInline
internal value class ServiceFailureCode(val code: String) {
    init {
        require(FORM.matches(code)) { "not a failure code" }
    }

    private companion object {
        val FORM = Regex("[A-Z][A-Z0-9_]{0,63}")
    }
}

/**
 * The failure document that the service executable writes as its last line before a non-zero exit:
 * `ServiceControlFailureDocument` in `kotlin/apps/control/.../KastServiceMain.kt`. Retirement admits only the Host
 * and coordinator variants. Any other line is no report.
 */
@Serializable
internal sealed interface ServiceRejection {
    val failure: ServiceFailureCode

    @Serializable
    @SerialName("MANAGED_HEADLESS_SHUTDOWN_REJECTED")
    data class Host(override val failure: ServiceFailureCode) : ServiceRejection

    @Serializable
    @SerialName("semantic_coordinator")
    data class Coordinator(override val failure: ServiceFailureCode) : ServiceRejection
}

private val serviceRejectionJson = Json { ignoreUnknownKeys = false }

/**
 * Decodes the last diagnostic line of a service executable. A line that is not an admitted document reports nothing.
 */
internal fun admitServiceRejection(line: String?): ServiceRejection? = line?.let {
    try {
        serviceRejectionJson.decodeFromString<ServiceRejection>(it)
    } catch (_: IllegalArgumentException) {
        null
    }
}

/**
 * The one document that `--internal-install managed-retire` writes on standard output when it rejects. The Go
 * activation decodes it as `retirementDocument` in `control-go/internal/install/activate.go`. `reported` is the stopped
 * process's own failure code, or null when it reported none.
 */
@Serializable
internal sealed interface ManagedRetirementRejection {
    /** The Host of [workspace] did not stop. */
    @Serializable
    @SerialName("HOST_REJECTED")
    data class Host(val workspace: String, val failure: ContainerFailure, val reported: ServiceFailureCode?) :
        ManagedRetirementRejection

    /** The semantic coordinator did not stop. */
    @Serializable
    @SerialName("COORDINATOR_REJECTED")
    data class Coordinator(val failure: LifecycleFailure, val reported: ServiceFailureCode?) :
        ManagedRetirementRejection

    /** The workspace records, their leases, or the shutdown fence were rejected before any Host was asked to stop. */
    @Serializable
    @SerialName("WORKSPACES_REJECTED")
    data class Workspaces(val failure: ContainerFailure) : ManagedRetirementRejection
}

internal fun ManagedRetirementRejection.asJson(): String =
    managementJson.encodeToString(ManagedRetirementRejection.serializer(), this)

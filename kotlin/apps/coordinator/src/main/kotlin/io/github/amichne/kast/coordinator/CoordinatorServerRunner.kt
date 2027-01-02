package io.github.amichne.kast.coordinator

import kotlinx.serialization.Serializable

@Serializable
enum class CoordinatorServerFailure {
    UNAVAILABLE,
    ARGUMENTS_REJECTED,
    CONFIGURATION_REJECTED,
    KAST_EXECUTABLE_REJECTED,
    USER_HOME_REJECTED,
    CODEX_EXECUTABLE_REJECTED,
    CODEX_HOME_REJECTED,
    STATE_DIRECTORY_REJECTED,
    PAYLOAD_LIMIT_EXCEEDED,
    SOCKET_PATH_REJECTED,
    PROVIDER_CONFIGURATION_REJECTED,
    PROTOCOL_CONFIGURATION_REJECTED,
    KAST_QUALIFICATION_REJECTED,
    CATALOG_REJECTED,
    CODEX_QUALIFICATION_REJECTED,
    THREAD_STORE_REJECTED,
    UPSTREAM_REJECTED,
    SERVER_REJECTED,
    READINESS_REJECTED,
    NATIVE_PROTOCOL_REJECTED,
    DESKTOP_DISCOVERY_REJECTED,
    INTERRUPTED,
}

sealed interface CoordinatorServerRun {
    data object Stopped : CoordinatorServerRun

    data class Rejected(val failure: CoordinatorServerFailure) : CoordinatorServerRun
}

fun interface CoordinatorServerRunner {
    fun serve(): CoordinatorServerRun
}

/** The last line of a service that did not start. The service log carries it to the caller that started the service. */
@Serializable data class CoordinatorServerRejection(val failure: CoordinatorServerFailure)

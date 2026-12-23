package io.github.amichne.kast.coordinator

internal enum class InstalledCoordinatorServerFailure {
    READINESS_REJECTED,
    KAST_QUALIFICATION_REJECTED,
    GRADLE_DEFINITION_REJECTED,
    CATALOG_REJECTED,
    CODEX_QUALIFICATION_REJECTED,
    THREAD_STORE_REJECTED,
    PAYLOAD_LIMIT_EXCEEDED,
    UPSTREAM_REJECTED,
    PUBLIC_SERVER_REJECTED,
}

internal fun InstalledCoordinatorServerFailure.serverFailure(): CoordinatorServerFailure =
    when (this) {
        InstalledCoordinatorServerFailure.READINESS_REJECTED -> CoordinatorServerFailure.READINESS_REJECTED
        InstalledCoordinatorServerFailure.KAST_QUALIFICATION_REJECTED ->
            CoordinatorServerFailure.KAST_QUALIFICATION_REJECTED
        InstalledCoordinatorServerFailure.GRADLE_DEFINITION_REJECTED,
        InstalledCoordinatorServerFailure.CATALOG_REJECTED -> CoordinatorServerFailure.CATALOG_REJECTED
        InstalledCoordinatorServerFailure.CODEX_QUALIFICATION_REJECTED ->
            CoordinatorServerFailure.CODEX_QUALIFICATION_REJECTED
        InstalledCoordinatorServerFailure.PAYLOAD_LIMIT_EXCEEDED -> CoordinatorServerFailure.PAYLOAD_LIMIT_EXCEEDED
        InstalledCoordinatorServerFailure.THREAD_STORE_REJECTED -> CoordinatorServerFailure.THREAD_STORE_REJECTED
        InstalledCoordinatorServerFailure.UPSTREAM_REJECTED -> CoordinatorServerFailure.UPSTREAM_REJECTED
        InstalledCoordinatorServerFailure.PUBLIC_SERVER_REJECTED -> CoordinatorServerFailure.SERVER_REJECTED
    }

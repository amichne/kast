package io.github.amichne.kast.coordinator.runtime

internal enum class CoordinatorControlRoute(val path: String) {
    CODEX("/"),
    RUNTIME("/kast-runtime"),
    MANAGEMENT(io.github.amichne.kast.coordinator.DaemonManagementProtocol.route),
    SEMANTIC("/kast-semantic"),
    PUBLIC_INVOCATION(io.github.amichne.kast.coordinator.PublicInvocationProtocol.route),
}

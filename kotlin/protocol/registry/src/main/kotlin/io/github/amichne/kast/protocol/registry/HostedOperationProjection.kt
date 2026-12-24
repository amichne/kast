package io.github.amichne.kast.protocol.registry

/** Closed IDE-host publication status owned by one canonical operation definition. */
enum class HostedExposure {
    PUBLIC,
    UNAVAILABLE,
}

/** The only mutation intent admitted by the first hosted writer slice. */
enum class HostedChangeIntent(val identity: String) {
    ADD_DECLARATION("ADD_DECLARATION")
}

/** Closed variant metadata for an operation's hosted surface. */
sealed interface HostedVariants {
    data object None : HostedVariants

    data class Intents(val intents: Set<HostedChangeIntent>) : HostedVariants
}

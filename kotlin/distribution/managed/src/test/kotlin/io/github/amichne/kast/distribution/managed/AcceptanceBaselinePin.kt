package io.github.amichne.kast.distribution.managed

import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** The checked-in installed-acceptance baseline pin, `config/ci/acceptance-baseline.json`. */
@Serializable
private data class AcceptanceBaselinePin(
    val schemaVersion: Int,
    val releaseTag: String,
    val runId: Long,
    val runAttempt: Int,
    val revision: String,
    val recordSha256: String,
    val platformBuild: String,
)

/**
 * The platform build that the pinned baseline's runtimes record. Upgrade acceptance installs that baseline first, so
 * every reader of recorded state must admit this build. The Gradle test task declares the pin as an input.
 */
internal fun pinnedBaselinePlatformBuild(): String =
    Json.decodeFromString<AcceptanceBaselinePin>(
            Files.readString(Path.of("../../../config/ci/acceptance-baseline.json"))
        )
        .platformBuild

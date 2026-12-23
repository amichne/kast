package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.runtime.CoordinatorSocketPath
import io.github.amichne.kast.coordinator.runtime.CoordinatorSocketPathFailure
import io.github.amichne.kast.kernel.Validation
import java.nio.file.Path

/** The coordinator's installation-owned endpoint. Only startup realizes a private alias. */
internal class CoordinatorPublicEndpoint internal constructor(private val installation: CoordinatorInstallationLayout) {
    val path: Path = installation.privatePublicSocket

    fun prepare(): Validation<CoordinatorSocketPath, CoordinatorSocketPathFailure> =
        CoordinatorSocketPath.prepareInstalled(installation.run.resolve("c.sock"))
}

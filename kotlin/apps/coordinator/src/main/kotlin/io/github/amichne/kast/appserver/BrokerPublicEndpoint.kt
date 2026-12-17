package io.github.amichne.kast.appserver

import io.github.amichne.kast.appserver.runtime.BrokerSocketPath
import io.github.amichne.kast.appserver.runtime.BrokerSocketPathFailure
import io.github.amichne.kast.kernel.Validation
import java.nio.file.Path

/** The coordinator's installation-owned endpoint. Only startup realizes a private alias. */
internal class BrokerPublicEndpoint internal constructor(private val installation: BrokerInstallationLayout) {
    val path: Path = installation.privatePublicSocket

    fun prepare(): Validation<BrokerSocketPath, BrokerSocketPathFailure> =
        BrokerSocketPath.prepareInstalled(installation.run.resolve("c.sock"))
}

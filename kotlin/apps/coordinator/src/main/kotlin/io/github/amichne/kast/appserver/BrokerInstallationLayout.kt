package io.github.amichne.kast.appserver

import io.github.amichne.kast.distribution.contract.InstallationLayout
import java.nio.file.Path

/** Physical executable selection determines the installed root for child launches and routing. */
internal class BrokerInstallationLayout private constructor(val installation: InstallationLayout) {
    val root: Path = installation.version.path
    val state: Path = installation.state.directory
    val broker: Path = installation.state.coordinator
    val readiness: Path = installation.state.coordinatorReadiness
    val run: Path = installation.state.run.directory
    val privatePublicSocket: Path = BrokerEndpointAliases.transportPath(installation.state.run.coordinatorSocket)
    val upstreamSocket: Path = BrokerUpstreamDirectories.transportPath(installation.state.run.upstreamSocket)

    companion object {
        /** The caller has established the physical installed executable. */
        fun from(kast: Path): BrokerInstallationLayout =
            BrokerInstallationLayout(InstallationLayout.ofKastExecutable(kast))
    }
}

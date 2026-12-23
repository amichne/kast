package io.github.amichne.kast.coordinator

import io.github.amichne.kast.distribution.contract.InstallationLayout
import java.nio.file.Path

/** Physical executable selection determines the installed root for child launches and routing. */
internal class CoordinatorInstallationLayout private constructor(val installation: InstallationLayout) {
    val root: Path = installation.version.path
    val state: Path = installation.state.directory
    val coordinator: Path = installation.state.coordinator
    val readiness: Path = installation.state.coordinatorReadiness
    val run: Path = installation.state.run.directory
    val privatePublicSocket: Path = CoordinatorEndpointAliases.transportPath(installation.state.run.coordinatorSocket)
    val upstreamSocket: Path = CoordinatorUpstreamDirectories.transportPath(installation.state.run.upstreamSocket)

    companion object {
        /** The caller has established the physical installed executable. */
        fun from(kast: Path): CoordinatorInstallationLayout =
            CoordinatorInstallationLayout(InstallationLayout.ofKastExecutable(kast))
    }
}

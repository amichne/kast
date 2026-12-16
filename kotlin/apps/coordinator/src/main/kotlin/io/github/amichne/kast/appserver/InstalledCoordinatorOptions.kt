package io.github.amichne.kast.appserver

import io.github.amichne.kast.appserver.runtime.BrokerSocketPath
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import java.nio.file.Path

internal class InstalledCoordinatorOptions(
    val kast: Path,
    val userHome: Path,
    val environment: Map<String, String>,
    val installation: InstallationLayout,
    val socket: BrokerSocketPath,
    val serviceDirectory: Path,
    val readiness: BrokerServiceReadiness,
    val configuration: ResolvedKastConfiguration,
    val activitySink: BrokerStartupActivitySink,
)

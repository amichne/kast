package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.runtime.CoordinatorSocketPath
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import java.nio.file.Path

internal class InstalledCoordinatorOptions(
    val kast: Path,
    val userHome: Path,
    val environment: Map<String, String>,
    val installation: InstallationLayout,
    val socket: CoordinatorSocketPath,
    val serviceDirectory: Path,
    val readiness: CoordinatorServiceReadiness,
    val configuration: ResolvedKastConfiguration,
    val activitySink: CoordinatorStartupActivitySink,
)

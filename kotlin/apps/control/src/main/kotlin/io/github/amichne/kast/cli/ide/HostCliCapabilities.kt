package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.coordinator.DaemonOperationClient
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscoverer

/** Workspace selection and the coordinator transport of one hosted invocation. */
internal class HostCliCapabilities(
    val roots: CanonicalRootDiscoverer,
    val read: DaemonOperationClient,
)

package io.github.amichne.kast.coordinator

// Filesystem effects are shared with the installed sidecar through distribution:managed.
internal typealias CoordinatorEndpointAliasReceipt =
    io.github.amichne.kast.distribution.managed.endpoint.InstalledEndpointAliasReceipt

internal typealias CoordinatorEndpointAliases =
    io.github.amichne.kast.distribution.managed.endpoint.InstalledEndpointAliases

internal typealias CoordinatorUpstreamDirectoryReceipt =
    io.github.amichne.kast.distribution.managed.endpoint.InstalledUpstreamDirectoryReceipt

internal typealias CoordinatorUpstreamDirectories =
    io.github.amichne.kast.distribution.managed.endpoint.InstalledUpstreamDirectories

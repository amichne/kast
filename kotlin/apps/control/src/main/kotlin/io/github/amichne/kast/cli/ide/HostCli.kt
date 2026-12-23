package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.cli.*
import io.github.amichne.kast.cli.direct.present
import io.github.amichne.kast.cli.projection.CliBoundaryDocuments
import io.github.amichne.kast.coordinator.DaemonChangeAction
import io.github.amichne.kast.coordinator.DaemonOperationCall
import io.github.amichne.kast.coordinator.DaemonOperationClient
import io.github.amichne.kast.coordinator.DaemonOperationClientRejection
import io.github.amichne.kast.coordinator.DaemonOperationResult
import io.github.amichne.kast.coordinator.diagnosticCode
import io.github.amichne.kast.coordinator.query.AdmittedPublicTool
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscoverer
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import java.nio.file.Path

/**
 * A canonical read with no public tool, such as `kast declared-effects check`, goes to the daemon as its typed request.
 */
internal fun executeCanonicalRead(
    read: io.github.amichne.kast.coordinator.DaemonCanonicalRead,
    start: Path,
    capabilities: HostCliCapabilities,
): CliExit =
    executeDaemonOperation(
        start,
        capabilities.roots,
        capabilities.read,
        io.github.amichne.kast.coordinator.DaemonOperationCall.Canonical(read),
    )

/** Direct transports pass the admitted request through to the daemon without a second JSON parser. */
internal fun executeAdmittedPublicTool(
    tool: AdmittedPublicTool,
    start: Path,
    capabilities: HostCliCapabilities,
): CliExit = executeAdmittedPublicTool(tool, start, capabilities.roots, capabilities.read)

internal fun executeAdmittedPublicTool(
    tool: AdmittedPublicTool,
    start: Path,
    roots: CanonicalRootDiscoverer,
    read: DaemonOperationClient,
): CliExit = executeDaemonOperation(start, roots, read, DaemonOperationCall.PublicTool(tool)).present(tool.outputDetail)

/** One phase of a controlled edit goes to the daemon as its typed request; the daemon admits it before any effect. */
internal fun executeChange(
    change: DaemonChangeAction,
    start: Path,
    capabilities: HostCliCapabilities,
): CliExit = executeDaemonOperation(start, capabilities.roots, capabilities.read, DaemonOperationCall.Change(change))

private fun executeDaemonOperation(
    start: Path,
    roots: CanonicalRootDiscoverer,
    read: DaemonOperationClient,
    call: DaemonOperationCall,
): CliExit {
    val root =
        when (val selected = roots.discover(start)) {
            is CanonicalRootDiscovery.Discovered -> selected.root
            is CanonicalRootDiscovery.Rejected ->
                return boundaryExit(CliBoundaryExitStatus.ROOT, selected.failure.name.lowercase())
        }
    return when (val result = read.read(root, call)) {
        is DaemonOperationResult.Complete -> CliExit.Complete(result.document)
        is DaemonOperationResult.Qualified -> CliExit.Qualified(result.document)
        is DaemonOperationResult.OperationRejected -> CliExit.OperationRejected(result.document)
        is DaemonOperationResult.Hosted -> CliExit.Complete(result.document)
        is DaemonOperationResult.Rejected -> semanticOperationRejected(result.failure)
    }
}

private fun semanticOperationRejected(rejection: DaemonOperationClientRejection): CliExit.BoundaryRejected {
    if (rejection is DaemonOperationClientRejection.Startup)
        return CliExit.BoundaryRejected(
            CliBoundaryExitStatus.RUNTIME,
            CliBoundaryDocuments.startupRejected(rejection),
            CliFailureCause.Runtime(rejection),
        )
    val server = (rejection as? DaemonOperationClientRejection.Server)?.failure
    return when (server) {
        is io.github.amichne.kast.coordinator.DaemonOperationFailure.ManagedWorkspace ->
            io.github.amichne.kast.cli.direct.managedWorkspaceRejected(server)
        is io.github.amichne.kast.coordinator.DaemonOperationFailure.Preparation,
        is io.github.amichne.kast.coordinator.DaemonOperationFailure.Workspace ->
            io.github.amichne.kast.cli.direct.managedPreparationRejected(server)
        else ->
            boundaryExit(CliBoundaryExitStatus.RUNTIME, rejection.diagnosticCode())
                .copy(cause = CliFailureCause.Runtime(rejection))
    }
}

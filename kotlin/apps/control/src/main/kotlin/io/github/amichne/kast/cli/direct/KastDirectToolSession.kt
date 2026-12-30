package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.cli.CliBoundaryExitStatus
import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.boundaryExit
import io.github.amichne.kast.cli.ide.HostCliCapabilities
import io.github.amichne.kast.cli.ide.executeAdmittedPublicTool
import io.github.amichne.kast.cli.ide.executeCanonicalRead
import io.github.amichne.kast.cli.ide.executeChange
import io.github.amichne.kast.cli.rpc.InvocationRecordKind
import io.github.amichne.kast.cli.rpc.OneShotInvocationRecord
import io.github.amichne.kast.cli.rpc.ToolResults
import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.coordinator.DaemonChangeAction
import io.github.amichne.kast.coordinator.DaemonOperationClient
import io.github.amichne.kast.coordinator.query.AdmittedPublicTool
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.FilesystemCanonicalRootDiscovery
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ChangeCleanupRequest
import io.github.amichne.kast.protocol.contract.ChangeRestoreRequest
import io.github.amichne.kast.protocol.registry.CanonicalAgentToolDefinitions
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.nio.file.Path

/** Shared native tool composition for the public CLI. */
internal class KastDirectToolSession(
    /** The public tools this installation serves. */
    val tools: Set<PublicToolIdentity>,
    val root: () -> CanonicalRootDiscovery,
    val invokePublic: (AdmittedPublicTool) -> CliExit,
    val admission: () -> InstalledToolAdmission = { InstalledToolAdmission.AVAILABLE },
    /** Null means the invocation cannot be made visible to lifecycle transitions, so it must not run. */
    val beginInvocation: (InvocationRecordKind) -> AutoCloseable? = { null },
    val invokeCommand: (CommandOperation) -> CliExit = { _ ->
        boundaryExit(CliBoundaryExitStatus.USAGE, "direct-tool-unsupported")
    },
) {
    fun supports(identity: PublicToolIdentity): Boolean = identity in tools

    fun invokeAdmitted(request: AdmittedPublicTool): CliExit =
        if (admission() == InstalledToolAdmission.AVAILABLE) invokePublic(request)
        else boundaryExit(CliBoundaryExitStatus.RUNTIME, "installation-shutdown")

    companion object {
        fun installed(
            directory: Path,
            environment: Map<String, String>,
        ): KastDirectToolSession? =
            when (val admitted = InstalledClientBinding.current(environment)) {
                is Refinement.Rejected -> null
                is Refinement.Refined -> installed(directory, admitted.value)
            }

        /**
         * [read] defaults to the socket client; inside the coordinator it is the coordinator's own executor, and the
         * [witness] is then the coordinator's operation lease.
         */
        fun installed(
            directory: Path,
            binding: InstalledClientBinding,
            read: DaemonOperationClient = CoordinatedToolClient(binding),
            witness: InvocationWitness = InvocationWitness.ProcessRecord,
        ): KastDirectToolSession? {
            val selected =
                CanonicalAgentToolDefinitions.all.filter { definition ->
                    PublicToolIdentity.entries.any { it.toolName == definition.name.value }
                }
            if (selected.size != PublicToolIdentity.entries.size) return null
            val root = { FilesystemCanonicalRootDiscovery.discover(directory) }
            val capabilities =
                HostCliCapabilities(
                    FilesystemCanonicalRootDiscovery,
                    read,
                )
            val changes = ControlledEdit.installed(root = directory, capabilities = capabilities)
            val invokePublic: (AdmittedPublicTool) -> CliExit = { request ->
                when (request.identity) {
                    PublicToolIdentity.ADD_DECLARATION,
                    PublicToolIdentity.REPLACE_BODY -> changes.invoke(request)
                    PublicToolIdentity.QUERY_SYMBOLS,
                    PublicToolIdentity.CHECK_DIAGNOSTICS -> {
                        ToolResults.prepare(request.identity)
                        executeAdmittedPublicTool(request, directory, capabilities)
                    }
                }
            }
            return KastDirectToolSession(
                tools = PublicToolIdentity.entries.toSet(),
                root = root,
                admission = binding::observe,
                invokePublic = invokePublic,
                beginInvocation = { kind -> witness.begin(binding, kind) },
                invokeCommand = { operation ->
                    when (operation) {
                        is CommandOperation.Read -> executeCanonicalRead(operation.read, directory, capabilities)
                        is CommandOperation.Restore ->
                            executeChange(DaemonChangeAction.Restore(operation.request), directory, capabilities)
                        is CommandOperation.Cleanup ->
                            executeChange(DaemonChangeAction.Cleanup(operation.request), directory, capabilities)
                    }
                },
            )
        }
    }
}

/** An operation that has no public tool. The public CLI reaches it by command, never by tool name. */
internal sealed interface CommandOperation {
    data class Read(val read: DaemonCanonicalRead) : CommandOperation

    /** Ends an interrupted edit. This one writes source. */
    data class Restore(val request: ChangeRestoreRequest) : CommandOperation

    /** Applies the edits of cleanup inspections. This one writes source. */
    data class Cleanup(val request: ChangeCleanupRequest) : CommandOperation
}

/** Who makes an in-flight invocation visible to installation lifecycle transitions. */
internal sealed interface InvocationWitness {
    fun begin(binding: InstalledClientBinding, kind: InvocationRecordKind): AutoCloseable?

    /** A separate process publishes a one-shot record, so retirement can admit its process and wait for it. */
    data object ProcessRecord : InvocationWitness {
        override fun begin(binding: InstalledClientBinding, kind: InvocationRecordKind): AutoCloseable? =
            OneShotInvocationRecord.begin(binding, kind)
    }

    /**
     * Inside the coordinator the operation lease holds the invocation, and coordinator retirement drains that lease. A
     * one-shot record would name the long-lived coordinator process, which retirement cannot admit as a one-shot owner.
     */
    data object CoordinatorLease : InvocationWitness {
        override fun begin(binding: InstalledClientBinding, kind: InvocationRecordKind): AutoCloseable? =
            if (binding.observe() == InstalledToolAdmission.AVAILABLE) AutoCloseable {} else null
    }
}

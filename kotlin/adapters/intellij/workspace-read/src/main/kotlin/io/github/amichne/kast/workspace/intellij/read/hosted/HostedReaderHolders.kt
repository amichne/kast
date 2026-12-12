package io.github.amichne.kast.workspace.intellij.read.hosted

import io.github.amichne.kast.workspace.contract.WorkspaceReadOperationIdentity
import java.util.UUID

/** The reads that held every reader when a waiting read's deadline ended, in a stable order. */
@ConsistentCopyVisibility
data class HostedReaderHolders private constructor(val traced: List<UUID>, val untraced: Int) {
    companion object {
        fun of(identities: List<WorkspaceReadOperationIdentity>): HostedReaderHolders =
            HostedReaderHolders(
                identities
                    .flatMap { identity ->
                        when (identity) {
                            is WorkspaceReadOperationIdentity.Traced -> listOf(identity.trace)
                            is WorkspaceReadOperationIdentity.Opaque -> emptyList()
                        }
                    }
                    .sorted(),
                identities.count { identity ->
                    when (identity) {
                        is WorkspaceReadOperationIdentity.Traced -> false
                        is WorkspaceReadOperationIdentity.Opaque -> true
                    }
                },
            )
    }
}

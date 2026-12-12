package io.github.amichne.kast.cli.projection

import io.github.amichne.kast.appserver.DaemonOperationClientRejection
import io.github.amichne.kast.appserver.PersistentBrokerServiceFailure
import io.github.amichne.kast.appserver.SemanticCoordinatorStartupFailure
import io.github.amichne.kast.appserver.diagnosticCode
import io.github.amichne.kast.appserver.query.PublicToolInputFailure
import io.github.amichne.kast.cli.CliBoundaryExitStatus
import io.github.amichne.kast.cli.CliTextDocument
import io.github.amichne.kast.cli.command.CliCommandFailure
import io.github.amichne.kast.cli.command.outputReason
import io.github.amichne.kast.cli.rpc.QuerySessionRejectionDetail
import io.github.amichne.kast.cli.rpc.publicToolInputRejectionDetail
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import kotlinx.serialization.Serializable

internal object CliBoundaryDocuments {
    val boundarySerializer: kotlinx.serialization.KSerializer<*> = BoundaryRejectedDocument.serializer()

    fun boundaryRejected(status: CliBoundaryExitStatus, reason: String): CanonicalJsonDocument =
        boundaryFactory.create(BoundaryRejectedDocument("rejected", status.name.lowercase(), reason))

    fun startupRejected(rejection: DaemonOperationClientRejection.Startup): CanonicalJsonDocument =
        boundaryFactory.create(
            BoundaryRejectedDocument("rejected", "runtime", rejection.diagnosticCode(), next = rejection.recovery())
        )

    fun publicInputRejected(failure: PublicToolInputFailure): CanonicalJsonDocument =
        boundaryFactory.create(
            BoundaryRejectedDocument(
                "rejected",
                "usage",
                "invalid-public-tool-arguments",
                publicToolInputRejectionDetail(failure),
            )
        )

    fun usageRejected(failure: CliCommandFailure, diagnostic: CliTextDocument): CanonicalJsonDocument =
        usageFactory.create(UsageRejectedDocument("rejected", "usage", failure.outputReason(), diagnostic.value))
}

@Serializable
private data class BoundaryRejectedDocument(
    val status: String,
    val boundary: String,
    val reason: String,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val detail: QuerySessionRejectionDetail? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val next: String? = null,
)

@Serializable
private data class UsageRejectedDocument(
    val status: String,
    val boundary: String,
    val reason: String,
    val diagnostic: String,
)

private val boundaryFactory = CanonicalJsonDocument.generated(BoundaryRejectedDocument.serializer())
private val usageFactory = CanonicalJsonDocument.generated(UsageRejectedDocument.serializer())

/** The reset command without confirmation only previews the effects. Never suggest deleting individual socket files. */
internal fun DaemonOperationClientRejection.Startup.recovery(): String? =
    when (val cause = failure) {
        SemanticCoordinatorStartupFailure.SocketUnrecorded,
        SemanticCoordinatorStartupFailure.OwnershipRejected -> REVIEW_COORDINATOR
        is SemanticCoordinatorStartupFailure.SubmissionRejected ->
            when (cause.failure) {
                PersistentBrokerServiceFailure.STALE_SOCKET_BUSY ->
                    "The coordinator socket is in use. Wait for the owner to finish, then check `kast status`."
                PersistentBrokerServiceFailure.STALE_SOCKET_MISMATCH,
                PersistentBrokerServiceFailure.SOCKET_UNRECORDED,
                PersistentBrokerServiceFailure.SOCKET_PATH_REJECTED,
                PersistentBrokerServiceFailure.SERVICE_RETIREMENT_REJECTED -> REVIEW_COORDINATOR
                else -> null
            }
        else -> null
    }

private const val REVIEW_COORDINATOR =
    "Kast could not verify coordinator ownership. Leave the socket in place. Run `kast status`, then " +
        "`kast reset` to preview what a reset would stop and delete if the conflict persists."

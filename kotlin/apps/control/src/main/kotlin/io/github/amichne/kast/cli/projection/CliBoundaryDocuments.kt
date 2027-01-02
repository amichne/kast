package io.github.amichne.kast.cli.projection

import io.github.amichne.kast.cli.CliBoundaryExitStatus
import io.github.amichne.kast.cli.rpc.QuerySessionRejectionDetail
import io.github.amichne.kast.cli.rpc.publicToolInputRejectionDetail
import io.github.amichne.kast.coordinator.DaemonOperationClientRejection
import io.github.amichne.kast.coordinator.PersistentCoordinatorServiceFailure
import io.github.amichne.kast.coordinator.SemanticCoordinatorStartupFailure
import io.github.amichne.kast.coordinator.diagnosticCode
import io.github.amichne.kast.coordinator.query.PublicToolInputFailure
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import kotlinx.serialization.Serializable

internal object CliBoundaryDocuments {
    val boundarySerializer: kotlinx.serialization.KSerializer<*> = BoundaryRejectedDocument.serializer()

    fun boundaryRejected(status: CliBoundaryExitStatus, reason: String): CanonicalJsonDocument =
        boundaryFactory.create(BoundaryRejectedDocument(boundary = status, failure = boundaryFailure(reason)))

    fun startupRejected(rejection: DaemonOperationClientRejection.Startup): CanonicalJsonDocument =
        boundaryFactory.create(
            BoundaryRejectedDocument(
                boundary = CliBoundaryExitStatus.RUNTIME,
                failure = boundaryFailure(rejection.diagnosticCode()),
                next = rejection.recovery(),
            )
        )

    fun publicInputRejected(failure: PublicToolInputFailure): CanonicalJsonDocument =
        boundaryFactory.create(
            BoundaryRejectedDocument(
                boundary = CliBoundaryExitStatus.USAGE,
                failure = "INVALID_PUBLIC_TOOL_ARGUMENTS",
                detail = publicToolInputRejectionDetail(failure),
            )
        )
}

/**
 * A boundary rejection spells its failure in SCREAMING_SNAKE, like every other public enumerated value. The codes are
 * composed from kebab-case prefixes and enum names, so this is the one place that spells them for the wire.
 */
private fun boundaryFailure(code: String): String = code.uppercase(java.util.Locale.ROOT).replace('-', '_')

/** The one status of a boundary rejection: the same `REJECTED` that a semantic rejection prints. */
@Serializable
private enum class BoundaryOutcome {
    REJECTED
}

@Serializable
@OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)
private data class BoundaryRejectedDocument(
    @kotlinx.serialization.Required val status: BoundaryOutcome = BoundaryOutcome.REJECTED,
    val boundary: CliBoundaryExitStatus,
    val failure: String,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val detail: QuerySessionRejectionDetail? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER) val next: String? = null,
)

private val boundaryFactory = CanonicalJsonDocument.generated(BoundaryRejectedDocument.serializer())

/** The reset command without confirmation only previews the effects. Never suggest deleting individual socket files. */
internal fun DaemonOperationClientRejection.Startup.recovery(): String? =
    when (val cause = failure) {
        SemanticCoordinatorStartupFailure.SocketUnrecorded,
        SemanticCoordinatorStartupFailure.OwnershipRejected -> REVIEW_COORDINATOR
        is SemanticCoordinatorStartupFailure.SubmissionRejected ->
            when (cause.failure) {
                PersistentCoordinatorServiceFailure.STALE_SOCKET_BUSY ->
                    "The coordinator socket is in use. Wait for the owner to finish, then check `kast status`."
                PersistentCoordinatorServiceFailure.STALE_SOCKET_MISMATCH,
                PersistentCoordinatorServiceFailure.SOCKET_UNRECORDED,
                PersistentCoordinatorServiceFailure.SOCKET_PATH_REJECTED,
                PersistentCoordinatorServiceFailure.SERVICE_RETIREMENT_REJECTED -> REVIEW_COORDINATOR
                else -> null
            }
        SemanticCoordinatorStartupFailure.GenerationReplaced,
        SemanticCoordinatorStartupFailure.InstallationFenced,
        SemanticCoordinatorStartupFailure.StartupRejected,
        SemanticCoordinatorStartupFailure.StartupTimedOut -> null
    }

private const val REVIEW_COORDINATOR =
    "Kast could not verify coordinator ownership. Leave the socket in place. Run `kast status`, then " +
        "`kast reset` to preview what a reset would stop and delete if the conflict persists."

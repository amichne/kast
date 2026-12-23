package io.github.amichne.kast.cli

import io.github.amichne.kast.cli.projection.CliBoundaryDocuments
import io.github.amichne.kast.coordinator.query.PublicToolInputFailure
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.OutputDocument

@kotlinx.serialization.Serializable
enum class CliBoundaryExitStatus(val code: Int) {
    USAGE(2),
    ROOT(3),
    RUNTIME(4),
    TRANSPORT(5),
    PROTOCOL(6),
    BOOTSTRAP(9),
}

/** Complete and exhaustive process result; every variant carries its explicit output policy. */
sealed interface CliExit {
    val code: Int
    val document: OutputDocument

    data class Delegated(override val code: Int) : CliExit {
        override val document: OutputDocument = CliDelegatedProcessOutput
    }

    data class Complete(override val document: OutputDocument) : CliExit {
        override val code: Int = 0
    }

    data class Qualified(override val document: CanonicalJsonDocument) : CliExit {
        override val code: Int = 0
    }

    data class OperationRejected(override val document: CanonicalJsonDocument) : CliExit {
        override val code: Int = 0
    }

    class PublicInputRejected internal constructor(val failure: PublicToolInputFailure) : CliExit {
        override val code: Int = CliBoundaryExitStatus.USAGE.code
        override val document: CanonicalJsonDocument = CliBoundaryDocuments.publicInputRejected(failure)
    }

    data class BoundaryRejected(
        val status: CliBoundaryExitStatus,
        override val document: CanonicalJsonDocument,
        val cause: CliFailureCause = CliFailureCause.Unspecified,
    ) : CliExit {
        override val code: Int = status.code
    }
}

internal fun boundaryExit(
    status: CliBoundaryExitStatus,
    reason: String,
): CliExit.BoundaryRejected =
    CliExit.BoundaryRejected(
        status,
        CliBoundaryDocuments.boundaryRejected(status, reason),
    )

/** Keeps the precise runtime failure for adapters with their own process policy. */
sealed interface CliFailureCause {
    data object Unspecified : CliFailureCause

    data class Runtime(val rejection: io.github.amichne.kast.coordinator.DaemonOperationClientRejection) :
        CliFailureCause
}

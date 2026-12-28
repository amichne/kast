@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.ChangeRestoreCommandDocument
import io.github.amichne.kast.protocol.contract.ChangeRestoreQualification
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreResult
import io.github.amichne.kast.protocol.contract.commands
import io.github.amichne.kast.protocol.contract.explanation
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The documents of a restore: how the edit ended, or why it did not end and which commands can end it. */
object CanonicalChangeRestoreCliDocuments {
    val endedSerializer: KSerializer<*>
        get() = ChangeRestoreEndedCliDocument.serializer()

    val rejectedSerializer: KSerializer<*>
        get() = ChangeRestoreRejectedCliDocument.serializer()

    fun project(
        outcome: OperationOutcome<ChangeRestoreResult, ChangeRestoreQualification, ChangeRestoreRejection>
    ): ProjectedOperationOutcome =
        projectClosedOutcome(
            outcome,
            complete = { result, live -> ended(ChangeRestoreEndedStatus.COMPLETE, result, live) },
            qualified = { result, _, live -> ended(ChangeRestoreEndedStatus.PARTIAL, result, live) },
            rejected = { rejection ->
                rejectedFactory.create(
                    ChangeRestoreRejectedCliDocument(
                        operation = ChangeRestoreOperation.CHANGE_RESTORE,
                        status = ChangeRestoreRejectedStatus.REJECTED,
                        message = rejection.explanation(),
                        cause = rejection,
                        commands = rejection.commands(),
                    )
                )
            },
        )

    private fun ended(
        status: ChangeRestoreEndedStatus,
        result: ChangeRestoreResult,
        live: LiveReadCliEvidence?,
    ): CanonicalJsonDocument =
        endedFactory.create(
            ChangeRestoreEndedCliDocument(
                operation = ChangeRestoreOperation.CHANGE_RESTORE,
                status = status,
                message = result.explanation(),
                result = result,
                live = live,
            )
        )
}

/** [operation] and [status] carry no default, so the generated schema requires them. */
@Serializable
private data class ChangeRestoreEndedCliDocument(
    val operation: ChangeRestoreOperation,
    val status: ChangeRestoreEndedStatus,
    val message: String,
    val result: ChangeRestoreResult,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val live: LiveReadCliEvidence? = null,
)

@Serializable
private data class ChangeRestoreRejectedCliDocument(
    val operation: ChangeRestoreOperation,
    val status: ChangeRestoreRejectedStatus,
    val message: String,
    val cause: ChangeRestoreRejection,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val commands: List<ChangeRestoreCommandDocument> = emptyList(),
)

/** The one operation these documents answer, so the generated schema admits no other name. */
@Serializable
private enum class ChangeRestoreOperation {
    @SerialName("change.restore") CHANGE_RESTORE
}

@Serializable
private enum class ChangeRestoreEndedStatus {
    COMPLETE,
    PARTIAL,
}

@Serializable
private enum class ChangeRestoreRejectedStatus {
    REJECTED
}

private val endedFactory = CanonicalJsonDocument.generated(ChangeRestoreEndedCliDocument.serializer())
private val rejectedFactory = CanonicalJsonDocument.generated(ChangeRestoreRejectedCliDocument.serializer())

@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.ChangeCleanupQualification
import io.github.amichne.kast.protocol.contract.ChangeCleanupRejection
import io.github.amichne.kast.protocol.contract.ChangeCleanupResult
import io.github.amichne.kast.protocol.contract.InspectionRunQualification
import io.github.amichne.kast.protocol.contract.InspectionRunRejection
import io.github.amichne.kast.protocol.contract.InspectionRunResult
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The documents of an inspection and of a cleanup. A partial answer has its gaps in the result. */
object CanonicalInspectionCliDocuments {
    val inspectedSerializer: KSerializer<*>
        get() = InspectedCliDocument.serializer()

    val inspectionRejectedSerializer: KSerializer<*>
        get() = InspectionRejectedCliDocument.serializer()

    val cleanedSerializer: KSerializer<*>
        get() = CleanedCliDocument.serializer()

    val cleanupRejectedSerializer: KSerializer<*>
        get() = CleanupRejectedCliDocument.serializer()

    fun projectRun(
        outcome: OperationOutcome<InspectionRunResult, InspectionRunQualification, InspectionRunRejection>
    ): ProjectedOperationOutcome =
        projectClosedOutcome(
            outcome,
            complete = { result, live -> inspected(InspectionAnsweredStatus.COMPLETE, result, live) },
            qualified = { result, _, live -> inspected(InspectionAnsweredStatus.PARTIAL, result, live) },
            rejected = { rejection ->
                inspectionRejectedFactory.create(
                    InspectionRejectedCliDocument(
                        operation = InspectionRunOperation.INSPECTION_RUN,
                        status = InspectionRejectedStatus.REJECTED,
                        cause = rejection,
                    )
                )
            },
        )

    fun projectCleanup(
        outcome: OperationOutcome<ChangeCleanupResult, ChangeCleanupQualification, ChangeCleanupRejection>
    ): ProjectedOperationOutcome =
        projectClosedOutcome(
            outcome,
            complete = { result, live -> cleaned(InspectionAnsweredStatus.COMPLETE, result, live) },
            qualified = { result, _, live -> cleaned(InspectionAnsweredStatus.PARTIAL, result, live) },
            rejected = { rejection ->
                cleanupRejectedFactory.create(
                    CleanupRejectedCliDocument(
                        operation = ChangeCleanupOperation.CHANGE_CLEANUP,
                        status = InspectionRejectedStatus.REJECTED,
                        cause = rejection,
                    )
                )
            },
        )

    private fun inspected(
        status: InspectionAnsweredStatus,
        result: InspectionRunResult,
        live: LiveReadCliEvidence?,
    ): CanonicalJsonDocument =
        inspectedFactory.create(
            InspectedCliDocument(
                operation = InspectionRunOperation.INSPECTION_RUN,
                status = status,
                result = result,
                live = live,
            )
        )

    private fun cleaned(
        status: InspectionAnsweredStatus,
        result: ChangeCleanupResult,
        live: LiveReadCliEvidence?,
    ): CanonicalJsonDocument =
        cleanedFactory.create(
            CleanedCliDocument(
                operation = ChangeCleanupOperation.CHANGE_CLEANUP,
                status = status,
                result = result,
                live = live,
            )
        )
}

/** [operation] and [status] carry no default, so the generated schema requires them. */
@Serializable
private data class InspectedCliDocument(
    val operation: InspectionRunOperation,
    val status: InspectionAnsweredStatus,
    val result: InspectionRunResult,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val live: LiveReadCliEvidence? = null,
)

@Serializable
private data class InspectionRejectedCliDocument(
    val operation: InspectionRunOperation,
    val status: InspectionRejectedStatus,
    val cause: InspectionRunRejection,
)

@Serializable
private data class CleanedCliDocument(
    val operation: ChangeCleanupOperation,
    val status: InspectionAnsweredStatus,
    val result: ChangeCleanupResult,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val live: LiveReadCliEvidence? = null,
)

@Serializable
private data class CleanupRejectedCliDocument(
    val operation: ChangeCleanupOperation,
    val status: InspectionRejectedStatus,
    val cause: ChangeCleanupRejection,
)

/** The one operation these documents answer, so the generated schema admits no other name. */
@Serializable
private enum class InspectionRunOperation {
    @SerialName("inspection.run") INSPECTION_RUN
}

@Serializable
private enum class ChangeCleanupOperation {
    @SerialName("change.cleanup") CHANGE_CLEANUP
}

@Serializable
private enum class InspectionAnsweredStatus {
    COMPLETE,
    PARTIAL,
}

@Serializable
private enum class InspectionRejectedStatus {
    REJECTED
}

private val inspectedFactory = CanonicalJsonDocument.generated(InspectedCliDocument.serializer())
private val inspectionRejectedFactory = CanonicalJsonDocument.generated(InspectionRejectedCliDocument.serializer())
private val cleanedFactory = CanonicalJsonDocument.generated(CleanedCliDocument.serializer())
private val cleanupRejectedFactory = CanonicalJsonDocument.generated(CleanupRejectedCliDocument.serializer())

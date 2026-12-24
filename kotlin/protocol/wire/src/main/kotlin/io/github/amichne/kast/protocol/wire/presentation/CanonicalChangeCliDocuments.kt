@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeApplyQualification
import io.github.amichne.kast.protocol.contract.ChangeApplyRejection
import io.github.amichne.kast.protocol.contract.ChangeApplyResult
import io.github.amichne.kast.protocol.contract.ChangeBindingComparison
import io.github.amichne.kast.protocol.contract.ChangeCompilerErrorDocument
import io.github.amichne.kast.protocol.contract.ChangeFilePreview
import io.github.amichne.kast.protocol.contract.ChangePlanQualification
import io.github.amichne.kast.protocol.contract.ChangePlanRejection
import io.github.amichne.kast.protocol.contract.ChangePlanResult
import io.github.amichne.kast.protocol.contract.ChangeRecoverQualification
import io.github.amichne.kast.protocol.contract.ChangeRecoverRejection
import io.github.amichne.kast.protocol.contract.ChangeRecoverResult
import io.github.amichne.kast.protocol.contract.ChangeRecoveryDocumentState
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object CanonicalChangeCliDocuments {
    fun projectPlan(
        outcome:
            OperationOutcome<
                ChangePlanResult,
                ChangePlanQualification,
                ChangePlanRejection,
            >
    ) =
        projectClosedOutcome(
            outcome,
            complete = { result, live ->
                planCompleteFactory.create(
                    ChangePlanCompleteCliDocument(
                        CanonicalOperation.CHANGE_PLAN.id.value,
                        "COMPLETE",
                        result.planIdentity.value,
                        result.changes.entries.map(ChangeFilePreview::cliDocument),
                        live = live,
                    )
                )
            },
            qualified = { result, qualification, live ->
                planQualifiedFactory.create(
                    ChangePlanQualifiedCliDocument(
                        CanonicalOperation.CHANGE_PLAN.id.value,
                        "PARTIAL",
                        result.planIdentity.value,
                        result.changes.entries.map(ChangeFilePreview::cliDocument),
                        qualification.name,
                        live = live,
                    )
                )
            },
            rejected = { rejection ->
                canonicalRejectedDocument(CanonicalOperation.CHANGE_PLAN, rejection.name)
            },
        )

    fun projectApplication(
        outcome:
            OperationOutcome<
                ChangeApplyResult,
                ChangeApplyQualification,
                ChangeApplyRejection,
            >
    ) =
        projectClosedOutcome(
            outcome,
            complete = { result, live -> applicationDocument(result, ApplicationStatus.COMPLETE, null, live) },
            qualified = { result, qualification, live ->
                applicationDocument(result, ApplicationStatus.PARTIAL, qualification.name, live)
            },
            rejected = { rejection ->
                canonicalRejectedDocument(CanonicalOperation.CHANGE_APPLY, rejection.name)
            },
        )

    fun projectRecovery(
        outcome:
            OperationOutcome<
                ChangeRecoverResult,
                ChangeRecoverQualification,
                ChangeRecoverRejection,
            >
    ) =
        projectClosedOutcome(
            outcome,
            complete = { result, live ->
                recoveryCompleteFactory.create(
                    ChangeRecoveryCompleteCliDocument(
                        CanonicalOperation.CHANGE_RECOVER.id.value,
                        "COMPLETE",
                        result.state.cliState(),
                        live = live,
                    )
                )
            },
            qualified = { result, qualification, live ->
                recoveryQualifiedFactory.create(
                    ChangeRecoveryQualifiedCliDocument(
                        CanonicalOperation.CHANGE_RECOVER.id.value,
                        "PARTIAL",
                        result.state.cliState(),
                        qualification.name,
                        live = live,
                    )
                )
            },
            rejected = { rejection ->
                canonicalRejectedDocument(CanonicalOperation.CHANGE_RECOVER, rejection.name)
            },
        )
}

@Serializable
private data class ChangePlanCompleteCliDocument(
    val operation: String,
    val status: String,
    @SerialName("plan_identity") val planIdentity: String,
    val changes: List<ChangeFilePreviewCliDocument>,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val live: LiveReadCliEvidence? = null,
)

@Serializable
private data class ChangePlanQualifiedCliDocument(
    val operation: String,
    val status: String,
    @SerialName("plan_identity") val planIdentity: String,
    val changes: List<ChangeFilePreviewCliDocument>,
    val qualification: String,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val live: LiveReadCliEvidence? = null,
)

/** Projection preserves the finite write effect and never invents a receipt for an unverified write. */
@Serializable
private enum class ApplicationStatus {
    COMPLETE,
    PARTIAL,
}

private fun applicationDocument(
    result: ChangeApplyResult,
    status: ApplicationStatus,
    qualification: String?,
    live: LiveReadCliEvidence?,
): CanonicalJsonDocument {
    val changes = result.changes.entries.map(ChangeFilePreview::cliDocument)
    return when (result) {
        is ChangeApplyResult.Verified -> verifiedDocument(result, status, changes, qualification, live)
        is ChangeApplyResult.VerifiedBody ->
            CanonicalJsonDocument.generated(VerifiedBodyApplicationDocument.serializer())
                .create(
                    VerifiedBodyApplicationDocument(
                        status,
                        result.receiptIdentity.value,
                        result.freshReference.value,
                        changes,
                        qualification,
                        live,
                    )
                )
        is ChangeApplyResult.AppliedUnverified ->
            CanonicalJsonDocument.generated(UnverifiedApplicationDocument.serializer())
                .create(
                    UnverifiedApplicationDocument(
                        status,
                        result.planIdentity.value,
                        result.reason.name,
                        changes,
                        qualification,
                        live,
                    )
                )
        is ChangeApplyResult.CompilerRejected -> compilerRejectedDocument(result, status, changes, qualification, live)
        is ChangeApplyResult.RecoveryRequired ->
            CanonicalJsonDocument.generated(RecoveryApplicationDocument.serializer())
                .create(
                    RecoveryApplicationDocument(
                        status,
                        result.planIdentity.value,
                        result.reason.name,
                        changes,
                        qualification,
                        live,
                    )
                )
    }
}

/** The receipt names the scope of the comparison, or states that it records none. */
@Serializable
@kotlinx.serialization.json.JsonClassDiscriminator("state")
private sealed interface BindingComparisonCliDocument {
    @Serializable @SerialName("NOT_RECORDED") data object NotRecorded : BindingComparisonCliDocument

    @Serializable @SerialName("COMPARED") data class Compared(val scope: String) : BindingComparisonCliDocument
}

private fun ChangeBindingComparison.cliDocument(): BindingComparisonCliDocument =
    when (this) {
        ChangeBindingComparison.NotRecorded -> BindingComparisonCliDocument.NotRecorded
        is ChangeBindingComparison.Compared -> BindingComparisonCliDocument.Compared(scope.name)
    }

@Serializable
private data class VerifiedApplicationDocument(
    val status: ApplicationStatus,
    @SerialName("receipt_identity") val receiptIdentity: String,
    @SerialName("binding_comparison") val bindingComparison: BindingComparisonCliDocument,
    val changes: List<ChangeFilePreviewCliDocument>,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val qualification: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val live: LiveReadCliEvidence? = null,
    val operation: String = "change.apply",
    val state: String = "VERIFIED",
)

@Serializable
private data class VerifiedBodyApplicationDocument(
    val status: ApplicationStatus,
    @SerialName("receipt_identity") val receiptIdentity: String,
    @SerialName("fresh_reference") val freshReference: String,
    val changes: List<ChangeFilePreviewCliDocument>,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val qualification: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val live: LiveReadCliEvidence? = null,
    val operation: String = "change.apply",
    val state: String = "VERIFIED",
)

@Serializable
private data class UnverifiedApplicationDocument(
    val status: ApplicationStatus,
    @SerialName("plan_identity") val planIdentity: String,
    val reason: String,
    val changes: List<ChangeFilePreviewCliDocument>,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val qualification: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val live: LiveReadCliEvidence? = null,
    val operation: String = "change.apply",
    val state: String = "APPLIED_UNVERIFIED",
)

private fun verifiedDocument(
    result: ChangeApplyResult.Verified,
    status: ApplicationStatus,
    changes: List<ChangeFilePreviewCliDocument>,
    qualification: String?,
    live: LiveReadCliEvidence?,
): CanonicalJsonDocument =
    CanonicalJsonDocument.generated(VerifiedApplicationDocument.serializer())
        .create(
            VerifiedApplicationDocument(
                status = status,
                receiptIdentity = result.receiptIdentity.value,
                bindingComparison = result.bindings.cliDocument(),
                changes = changes,
                qualification = qualification,
                live = live,
            )
        )

private fun compilerRejectedDocument(
    result: ChangeApplyResult.CompilerRejected,
    status: ApplicationStatus,
    changes: List<ChangeFilePreviewCliDocument>,
    qualification: String?,
    live: LiveReadCliEvidence?,
): CanonicalJsonDocument =
    CanonicalJsonDocument.generated(CompilerRejectedApplicationDocument.serializer())
        .create(
            CompilerRejectedApplicationDocument(
                status,
                result.planIdentity.value,
                result.errors.entries.map(ChangeCompilerErrorDocument::from),
                result.errors.total,
                changes,
                qualification,
                live,
            )
        )

@Serializable
private data class CompilerRejectedApplicationDocument(
    val status: ApplicationStatus,
    @SerialName("plan_identity") val planIdentity: String,
    @SerialName("compiler_errors") val compilerErrors: List<ChangeCompilerErrorDocument>,
    @SerialName("compiler_error_count") val compilerErrorCount: Int,
    val changes: List<ChangeFilePreviewCliDocument>,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val qualification: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val live: LiveReadCliEvidence? = null,
    val operation: String = "change.apply",
    val state: String = "COMPILER_REJECTED",
)

@Serializable
private data class RecoveryApplicationDocument(
    val status: ApplicationStatus,
    @SerialName("plan_identity") val planIdentity: String,
    val reason: String,
    val changes: List<ChangeFilePreviewCliDocument>,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val qualification: String? = null,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val live: LiveReadCliEvidence? = null,
    val operation: String = "change.apply",
    val state: String = "RECOVERY_REQUIRED",
)

@Serializable
private data class ChangeFilePreviewCliDocument(
    val path: String,
    val kind: String,
    val diff: String,
)

private fun ChangeFilePreview.cliDocument(): ChangeFilePreviewCliDocument =
    ChangeFilePreviewCliDocument(path.value, kind.name, diff.value)

@Serializable
private data class ChangeRecoveryCompleteCliDocument(
    val operation: String,
    val status: String,
    val state: ChangeRecoveryCliState,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val live: LiveReadCliEvidence? = null,
)

@Serializable
private data class ChangeRecoveryQualifiedCliDocument(
    val operation: String,
    val status: String,
    val state: ChangeRecoveryCliState,
    val qualification: String,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    val live: LiveReadCliEvidence? = null,
)

/** Closed recovery states shared by the CLI projection and its one-call mutation consumers. */
@Serializable
enum class ChangeRecoveryCliState {
    PRIOR_STATE,
    ROLLED_BACK,
    RECOVERY_REQUIRED,
}

private fun ChangeRecoveryDocumentState.cliState(): ChangeRecoveryCliState =
    when (this) {
        ChangeRecoveryDocumentState.PRIOR_STATE -> ChangeRecoveryCliState.PRIOR_STATE
        ChangeRecoveryDocumentState.ROLLED_BACK -> ChangeRecoveryCliState.ROLLED_BACK
        ChangeRecoveryDocumentState.RECOVERY_REQUIRED -> ChangeRecoveryCliState.RECOVERY_REQUIRED
    }

private val planCompleteFactory = CanonicalJsonDocument.generated(ChangePlanCompleteCliDocument.serializer())
private val planQualifiedFactory = CanonicalJsonDocument.generated(ChangePlanQualifiedCliDocument.serializer())
private val recoveryCompleteFactory = CanonicalJsonDocument.generated(ChangeRecoveryCompleteCliDocument.serializer())
private val recoveryQualifiedFactory = CanonicalJsonDocument.generated(ChangeRecoveryQualifiedCliDocument.serializer())

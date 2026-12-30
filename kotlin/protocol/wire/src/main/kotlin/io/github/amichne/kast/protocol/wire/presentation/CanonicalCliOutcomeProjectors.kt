@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.protocol.contract.CallReplacementPlanQualification
import io.github.amichne.kast.protocol.contract.CallReplacementPlanRejection
import io.github.amichne.kast.protocol.contract.CallReplacementPlanResult
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeApplyQualification
import io.github.amichne.kast.protocol.contract.ChangeApplyRejection
import io.github.amichne.kast.protocol.contract.ChangeApplyResult
import io.github.amichne.kast.protocol.contract.ChangeCleanupQualification
import io.github.amichne.kast.protocol.contract.ChangeCleanupRejection
import io.github.amichne.kast.protocol.contract.ChangeCleanupResult
import io.github.amichne.kast.protocol.contract.ChangePlanQualification
import io.github.amichne.kast.protocol.contract.ChangePlanRejection
import io.github.amichne.kast.protocol.contract.ChangePlanResult
import io.github.amichne.kast.protocol.contract.ChangeRecoverQualification
import io.github.amichne.kast.protocol.contract.ChangeRecoverRejection
import io.github.amichne.kast.protocol.contract.ChangeRecoverResult
import io.github.amichne.kast.protocol.contract.ChangeRestoreQualification
import io.github.amichne.kast.protocol.contract.ChangeRestoreRejection
import io.github.amichne.kast.protocol.contract.ChangeRestoreResult
import io.github.amichne.kast.protocol.contract.DiagnosticCheckFailure
import io.github.amichne.kast.protocol.contract.DiagnosticCheckQualification
import io.github.amichne.kast.protocol.contract.DiagnosticCheckResult
import io.github.amichne.kast.protocol.contract.InspectionRunQualification
import io.github.amichne.kast.protocol.contract.InspectionRunRejection
import io.github.amichne.kast.protocol.contract.InspectionRunResult
import io.github.amichne.kast.protocol.contract.OperationQualification
import io.github.amichne.kast.protocol.contract.OperationRejection
import io.github.amichne.kast.protocol.contract.OperationResult
import io.github.amichne.kast.protocol.contract.QueryRunFailure
import io.github.amichne.kast.protocol.contract.QueryRunQualification
import io.github.amichne.kast.protocol.contract.QueryRunResult
import io.github.amichne.kast.protocol.contract.SourceReadFailure
import io.github.amichne.kast.protocol.contract.SourceReadQualification
import io.github.amichne.kast.protocol.contract.SourceReadResult
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

val sourceReadCliProjector =
    OperationOutcomeProjector<
        SourceReadResult,
        SourceReadQualification,
        SourceReadFailure,
    > { outcome ->
        CanonicalSourceReadCliDocuments.project(outcome)
    }

val queryRunCliProjector =
    OperationOutcomeProjector<
        QueryRunResult,
        QueryRunQualification,
        QueryRunFailure,
    > { outcome ->
        CanonicalQueryCliDocuments.project(outcome)
    }

val diagnosticCheckCliProjector =
    OperationOutcomeProjector<
        DiagnosticCheckResult,
        DiagnosticCheckQualification,
        DiagnosticCheckFailure,
    > { outcome ->
        CanonicalReadCliDocuments.projectDiagnostics(outcome)
    }

val declaredEffectsCheckCliProjector =
    OperationOutcomeProjector<
        io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckResult,
        io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckQualification,
        io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRejection,
    > { outcome ->
        CanonicalDeclaredEffectsCheckCliDocuments.project(outcome)
    }

val callReplacementPlanCliProjector =
    OperationOutcomeProjector<
        CallReplacementPlanResult,
        CallReplacementPlanQualification,
        CallReplacementPlanRejection,
    > { outcome ->
        CanonicalCallReplacementPlanCliDocuments.project(outcome)
    }

val inspectionRunCliProjector =
    OperationOutcomeProjector<
        InspectionRunResult,
        InspectionRunQualification,
        InspectionRunRejection,
    > { outcome ->
        CanonicalInspectionCliDocuments.projectRun(outcome)
    }

val changePlanCliProjector =
    OperationOutcomeProjector<
        ChangePlanResult,
        ChangePlanQualification,
        ChangePlanRejection,
    > { outcome ->
        CanonicalChangeCliDocuments.projectPlan(outcome)
    }

val changeApplyCliProjector =
    OperationOutcomeProjector<
        ChangeApplyResult,
        ChangeApplyQualification,
        ChangeApplyRejection,
    > { outcome ->
        CanonicalChangeCliDocuments.projectApplication(outcome)
    }

val changeRecoverCliProjector =
    OperationOutcomeProjector<
        ChangeRecoverResult,
        ChangeRecoverQualification,
        ChangeRecoverRejection,
    > { outcome ->
        CanonicalChangeCliDocuments.projectRecovery(outcome)
    }

val changeRestoreCliProjector =
    OperationOutcomeProjector<
        ChangeRestoreResult,
        ChangeRestoreQualification,
        ChangeRestoreRejection,
    > { outcome ->
        CanonicalChangeRestoreCliDocuments.project(outcome)
    }

val changeCleanupCliProjector =
    OperationOutcomeProjector<
        ChangeCleanupResult,
        ChangeCleanupQualification,
        ChangeCleanupRejection,
    > { outcome ->
        CanonicalInspectionCliDocuments.projectCleanup(outcome)
    }

fun <
    Result : OperationResult,
    Qualification : OperationQualification,
    Rejection : OperationRejection,
> projectClosedOutcome(
    outcome: OperationOutcome<Result, Qualification, Rejection>,
    complete: (Result, LiveReadCliEvidence?) -> CanonicalJsonDocument,
    qualified: (Result, Qualification, LiveReadCliEvidence?) -> CanonicalJsonDocument,
    rejected: (Rejection) -> CanonicalJsonDocument,
): ProjectedOperationOutcome =
    when (outcome) {
        is OperationOutcome.Complete ->
            ProjectedOperationOutcome.Complete(
                complete(outcome.evidence.payload, outcome.evidence.basis.liveDocument())
            )
        is OperationOutcome.Qualified ->
            ProjectedOperationOutcome.Qualified(
                qualified(outcome.evidence.payload, outcome.qualification, outcome.evidence.basis.liveDocument())
            )
        is OperationOutcome.Rejected -> ProjectedOperationOutcome.Rejected(rejected(outcome.reason))
    }

@Serializable
private data class RejectedCliDocument(
    val operation: String,
    val status: String,
    val reason: String,
    @kotlinx.serialization.EncodeDefault(kotlinx.serialization.EncodeDefault.Mode.NEVER)
    @kotlinx.serialization.SerialName("execution_budget")
    val executionBudget: io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence =
        io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence.Absent,
)

private val rejectedDocumentFactory = CanonicalJsonDocument.generated(RejectedCliDocument.serializer())

fun canonicalRejectedDocument(
    operation: CanonicalOperation,
    reason: String,
    executionBudget: io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence =
        io.github.amichne.kast.protocol.contract.ExecutionBudgetPresence.Absent,
): CanonicalJsonDocument =
    rejectedDocumentFactory.create(
        RejectedCliDocument(
            operation = operation.id.value,
            status = "REJECTED",
            reason = reason,
            executionBudget = executionBudget,
        )
    )

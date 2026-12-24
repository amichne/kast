package io.github.amichne.kast.runtime.hosted

import com.intellij.openapi.project.Project
import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.change.intellij.observeEditedSourceErrors
import io.github.amichne.kast.change.protocol.liveChangeEvidence
import io.github.amichne.kast.change.protocol.protocolPreview
import io.github.amichne.kast.change.verify.EditedSourceError
import io.github.amichne.kast.change.verify.EditedSourceErrorObservation
import io.github.amichne.kast.change.verify.EditedSourceErrors
import io.github.amichne.kast.change.verify.LiveVerificationFailure
import io.github.amichne.kast.diagnostic.contract.DiagnosticOperations
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeApplyQualification
import io.github.amichne.kast.protocol.contract.ChangeApplyResult
import io.github.amichne.kast.protocol.contract.ChangeApplyUnverifiedReason
import io.github.amichne.kast.protocol.contract.ChangeCompilerError
import io.github.amichne.kast.protocol.contract.ChangeCompilerErrors
import io.github.amichne.kast.protocol.contract.ChangePreviewPath
import io.github.amichne.kast.protocol.contract.SourceColumnNumberDocument
import io.github.amichne.kast.protocol.contract.SourceLineNumberDocument
import io.github.amichne.kast.workspace.intellij.read.hosted.HostedSemanticReadContext

/** Why an applied edit has no receipt. Compiler errors replace the general reason only when the compiler gave them. */
internal sealed interface HostedVerificationRejection {
    data class Unconfirmed(val reason: ChangeApplyUnverifiedReason) : HostedVerificationRejection

    data class CompilerErrors(val errors: ChangeCompilerErrors) : HostedVerificationRejection
}

/** Runs in the read of the failed verification, so the errors describe the edited source and not the restored one. */
internal suspend fun explainVerificationFailure(
    project: Project,
    context: HostedSemanticReadContext,
    plan: LiveChangePlan,
    failure: LiveVerificationFailure,
    diagnostics: DiagnosticOperations,
): HostedVerificationRejection {
    val unconfirmed = HostedVerificationRejection.Unconfirmed(failure.unverifiedReason())
    return when (failure) {
        LiveVerificationFailure.ORIGINAL_OWNER_MISMATCH,
        LiveVerificationFailure.MODEL_MOVED,
        LiveVerificationFailure.CURRENT_STATE_UNAVAILABLE,
        LiveVerificationFailure.SOURCE_POSTIMAGE_MISMATCH,
        LiveVerificationFailure.BINDING_SCOPE_NOT_COVERED,
        LiveVerificationFailure.EXISTING_BINDING_CAPTURED,
        LiveVerificationFailure.BINDING_COMPARISON_UNSUPPORTED -> unconfirmed
        LiveVerificationFailure.COMPILER_OBSERVATION_REJECTED,
        LiveVerificationFailure.RELATION_EVIDENCE_REJECTED,
        LiveVerificationFailure.TRAVERSAL_EVIDENCE_REJECTED,
        LiveVerificationFailure.DIAGNOSTIC_EVIDENCE_REJECTED,
        LiveVerificationFailure.SEMANTIC_DELTA_REJECTED ->
            when (val observed = observeEditedSourceErrors(project, context, plan.target.file, diagnostics)) {
                is EditedSourceErrorObservation.Observed ->
                    HostedVerificationRejection.CompilerErrors(
                        observed.errors.protocolErrors(plan.protocolPreview().entries.first().path)
                    )
                EditedSourceErrorObservation.NoErrors,
                EditedSourceErrorObservation.Unavailable -> unconfirmed
            }
    }
}

internal fun LiveVerificationFailure.unverifiedReason(): ChangeApplyUnverifiedReason =
    when (this) {
        LiveVerificationFailure.ORIGINAL_OWNER_MISMATCH -> ChangeApplyUnverifiedReason.ORIGINAL_OWNER_MISMATCH
        LiveVerificationFailure.MODEL_MOVED -> ChangeApplyUnverifiedReason.MODEL_MOVED
        LiveVerificationFailure.CURRENT_STATE_UNAVAILABLE -> ChangeApplyUnverifiedReason.CURRENT_STATE_UNAVAILABLE
        LiveVerificationFailure.SOURCE_POSTIMAGE_MISMATCH -> ChangeApplyUnverifiedReason.SOURCE_POSTIMAGE_MISMATCH
        LiveVerificationFailure.COMPILER_OBSERVATION_REJECTED ->
            ChangeApplyUnverifiedReason.COMPILER_OBSERVATION_REJECTED
        LiveVerificationFailure.RELATION_EVIDENCE_REJECTED -> ChangeApplyUnverifiedReason.RELATION_EVIDENCE_REJECTED
        LiveVerificationFailure.TRAVERSAL_EVIDENCE_REJECTED -> ChangeApplyUnverifiedReason.TRAVERSAL_EVIDENCE_REJECTED
        LiveVerificationFailure.DIAGNOSTIC_EVIDENCE_REJECTED -> ChangeApplyUnverifiedReason.DIAGNOSTIC_EVIDENCE_REJECTED
        LiveVerificationFailure.SEMANTIC_DELTA_REJECTED -> ChangeApplyUnverifiedReason.SEMANTIC_DELTA_REJECTED
        LiveVerificationFailure.BINDING_SCOPE_NOT_COVERED -> ChangeApplyUnverifiedReason.BINDING_SCOPE_NOT_COVERED
        LiveVerificationFailure.EXISTING_BINDING_CAPTURED -> ChangeApplyUnverifiedReason.EXISTING_BINDING_CAPTURED
        LiveVerificationFailure.BINDING_COMPARISON_UNSUPPORTED ->
            ChangeApplyUnverifiedReason.BINDING_COMPARISON_UNSUPPORTED
    }

internal fun EditedSourceErrors.protocolErrors(path: ChangePreviewPath): ChangeCompilerErrors =
    when (
        val admitted =
            ChangeCompilerErrors.admit(
                all.take(ChangeCompilerErrors.MAXIMUM_ENTRIES).map { it.protocolError(path) },
                all.size,
            )
    ) {
        is Refinement.Refined -> admitted.value
        is Refinement.Rejected -> error("Observed compiler errors cannot be projected: ${admitted.failure}")
    }

private fun EditedSourceError.protocolError(path: ChangePreviewPath): ChangeCompilerError =
    ChangeCompilerError(
        path = path,
        line =
            when (val line = SourceLineNumberDocument.parse(position.line.toLong())) {
                is Refinement.Refined -> line.value
                is Refinement.Rejected -> error("Observed source line cannot be projected: ${line.failure}")
            },
        column =
            when (val column = SourceColumnNumberDocument.parse(position.column.toLong())) {
                is Refinement.Refined -> column.value
                is Refinement.Rejected -> error("Observed source column cannot be projected: ${column.failure}")
            },
        code = hostedProtocolText(code.value),
        message = hostedProtocolText(message.value),
    )

internal fun withoutReceipt(plan: LiveChangePlan, rejection: HostedVerificationRejection): HostedApplyOutcome =
    when (rejection) {
        is HostedVerificationRejection.Unconfirmed -> unverified(plan, rejection.reason)
        is HostedVerificationRejection.CompilerErrors ->
            OperationOutcome.Qualified(
                liveChangeEvidence(
                    CanonicalOperation.CHANGE_APPLY,
                    plan.basis.observation.reference,
                    ChangeApplyResult.CompilerRejected(
                        hostedProtocolText("plan:${plan.planId.value}"),
                        plan.protocolPreview(),
                        rejection.errors,
                    ),
                ),
                ChangeApplyQualification.APPLIED_UNVERIFIED,
            )
    }

package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.ChangeApplyQualification
import io.github.amichne.kast.protocol.contract.ChangeApplyRecoveryReason
import io.github.amichne.kast.protocol.contract.ChangeApplyRejection
import io.github.amichne.kast.protocol.contract.ChangeApplyResult
import io.github.amichne.kast.protocol.contract.ChangeApplyUnverifiedReason
import io.github.amichne.kast.protocol.contract.ChangeCompilerErrorDocument
import io.github.amichne.kast.protocol.contract.ChangeCompilerErrors
import io.github.amichne.kast.protocol.contract.ChangeFilePreview
import io.github.amichne.kast.protocol.contract.ChangeFilePreviewKind
import io.github.amichne.kast.protocol.contract.ChangeFilePreviewSet
import io.github.amichne.kast.protocol.contract.ChangePlanQualification
import io.github.amichne.kast.protocol.contract.ChangePlanRejection
import io.github.amichne.kast.protocol.contract.ChangePlanResult
import io.github.amichne.kast.protocol.contract.ChangePreviewDiff
import io.github.amichne.kast.protocol.contract.ChangePreviewPath
import io.github.amichne.kast.protocol.contract.ChangeRecoverQualification
import io.github.amichne.kast.protocol.contract.ChangeRecoverRejection
import io.github.amichne.kast.protocol.contract.ChangeRecoverResult
import io.github.amichne.kast.protocol.contract.ChangeRecoveryDocumentState
import io.github.amichne.kast.protocol.contract.ProtocolText

internal fun ChangeApplyResult.toSerializableDocument(): ChangeApplyResultDocument =
    when (this) {
        is ChangeApplyResult.Verified ->
            ChangeApplyResultDocument.Verified(
                receiptIdentity.value,
                changes.entries.map(ChangeFilePreview::toSerializableDocument),
            )
        is ChangeApplyResult.VerifiedBody ->
            ChangeApplyResultDocument.VerifiedBody(
                receiptIdentity.value,
                freshReference.value,
                changes.entries.map(ChangeFilePreview::toSerializableDocument),
            )
        is ChangeApplyResult.AppliedUnverified ->
            ChangeApplyResultDocument.AppliedUnverified(
                planIdentity.value,
                changes.entries.map(ChangeFilePreview::toSerializableDocument),
                reason.toSerializableDocument(),
            )
        is ChangeApplyResult.CompilerRejected ->
            ChangeApplyResultDocument.CompilerRejected(
                planIdentity.value,
                changes.entries.map(ChangeFilePreview::toSerializableDocument),
                errors.entries.map(ChangeCompilerErrorDocument::from),
                errors.total,
            )
        is ChangeApplyResult.RecoveryRequired ->
            ChangeApplyResultDocument.RecoveryRequired(
                planIdentity.value,
                changes.entries.map(ChangeFilePreview::toSerializableDocument),
                reason.toSerializableDocument(),
            )
    }

/** Wire state retains whether a verified receipt exists; unverified effects carry only their plan identity. */
internal fun ChangeApplyResultDocument.toContract(): WireDocumentConversion<ChangeApplyResult> =
    when (this) {
        is ChangeApplyResultDocument.Verified ->
            combineConverted(
                receiptIdentity.refineChangeProtocolText(),
                changes.toContract(),
                ChangeApplyResult::Verified,
            )
        is ChangeApplyResultDocument.VerifiedBody ->
            combineConverted(
                receiptIdentity.refineChangeProtocolText(),
                freshReference.refineChangeProtocolText(),
                changes.toContract(),
                ChangeApplyResult::VerifiedBody,
            )
        is ChangeApplyResultDocument.AppliedUnverified ->
            combineConverted(planIdentity.refineChangeProtocolText(), changes.toContract()) { plan, changes ->
                ChangeApplyResult.AppliedUnverified(plan, changes, reason.toContract())
            }
        is ChangeApplyResultDocument.CompilerRejected ->
            combineConverted(
                planIdentity.refineChangeProtocolText(),
                changes.toContract(),
                compilerErrors.toContract(compilerErrorCount),
                ChangeApplyResult::CompilerRejected,
            )
        is ChangeApplyResultDocument.RecoveryRequired ->
            combineConverted(planIdentity.refineChangeProtocolText(), changes.toContract()) { plan, changes ->
                ChangeApplyResult.RecoveryRequired(plan, changes, reason.toContract())
            }
    }

private fun List<ChangeCompilerErrorDocument>.toContract(total: Int): WireDocumentConversion<ChangeCompilerErrors> =
    ChangeCompilerErrors.admitDocuments(this, total).toWireDocumentConversion()

internal fun ChangeApplyQualification.toSerializableDocument(): ChangeApplyQualificationDocument =
    when (this) {
        ChangeApplyQualification.APPLIED_UNVERIFIED -> ChangeApplyQualificationDocument.APPLIED_UNVERIFIED
        ChangeApplyQualification.RECOVERY_REQUIRED -> ChangeApplyQualificationDocument.RECOVERY_REQUIRED
    }

internal fun ChangeApplyQualificationDocument.toContract(): WireDocumentConversion<ChangeApplyQualification> =
    WireDocumentConversion.Converted(
        when (this) {
            ChangeApplyQualificationDocument.APPLIED_UNVERIFIED -> ChangeApplyQualification.APPLIED_UNVERIFIED
            ChangeApplyQualificationDocument.RECOVERY_REQUIRED -> ChangeApplyQualification.RECOVERY_REQUIRED
        }
    )

internal fun ChangeApplyRejection.toSerializableDocument(): ChangeApplyRejectionDocument =
    when (this) {
        ChangeApplyRejection.PLAN_NOT_FOUND -> ChangeApplyRejectionDocument.PLAN_NOT_FOUND
        ChangeApplyRejection.ROOT_MISMATCH -> ChangeApplyRejectionDocument.ROOT_MISMATCH
        ChangeApplyRejection.GENERATION_STALE -> ChangeApplyRejectionDocument.GENERATION_STALE
        ChangeApplyRejection.CONTENT_CHANGED -> ChangeApplyRejectionDocument.CONTENT_CHANGED
        ChangeApplyRejection.WRITE_SCOPE_REJECTED -> ChangeApplyRejectionDocument.WRITE_SCOPE_REJECTED
        ChangeApplyRejection.ROLLED_BACK -> ChangeApplyRejectionDocument.ROLLED_BACK
        ChangeApplyRejection.RECOVERY_REQUIRED -> ChangeApplyRejectionDocument.RECOVERY_REQUIRED
        ChangeApplyRejection.RESULTING_GENERATION_UNAVAILABLE ->
            ChangeApplyRejectionDocument.RESULTING_GENERATION_UNAVAILABLE
        ChangeApplyRejection.OBLIGATION_FAILED -> ChangeApplyRejectionDocument.OBLIGATION_FAILED
        ChangeApplyRejection.DIAGNOSTIC_REGRESSION -> ChangeApplyRejectionDocument.DIAGNOSTIC_REGRESSION
        ChangeApplyRejection.SEMANTIC_DELTA_REJECTED -> ChangeApplyRejectionDocument.SEMANTIC_DELTA_REJECTED
    }

internal fun ChangeApplyRejectionDocument.toContract(): WireDocumentConversion<ChangeApplyRejection> =
    WireDocumentConversion.Converted(
        when (this) {
            ChangeApplyRejectionDocument.PLAN_NOT_FOUND -> ChangeApplyRejection.PLAN_NOT_FOUND
            ChangeApplyRejectionDocument.ROOT_MISMATCH -> ChangeApplyRejection.ROOT_MISMATCH
            ChangeApplyRejectionDocument.GENERATION_STALE -> ChangeApplyRejection.GENERATION_STALE
            ChangeApplyRejectionDocument.CONTENT_CHANGED -> ChangeApplyRejection.CONTENT_CHANGED
            ChangeApplyRejectionDocument.WRITE_SCOPE_REJECTED -> ChangeApplyRejection.WRITE_SCOPE_REJECTED
            ChangeApplyRejectionDocument.ROLLED_BACK -> ChangeApplyRejection.ROLLED_BACK
            ChangeApplyRejectionDocument.RECOVERY_REQUIRED -> ChangeApplyRejection.RECOVERY_REQUIRED
            ChangeApplyRejectionDocument.RESULTING_GENERATION_UNAVAILABLE ->
                ChangeApplyRejection.RESULTING_GENERATION_UNAVAILABLE
            ChangeApplyRejectionDocument.OBLIGATION_FAILED -> ChangeApplyRejection.OBLIGATION_FAILED
            ChangeApplyRejectionDocument.DIAGNOSTIC_REGRESSION -> ChangeApplyRejection.DIAGNOSTIC_REGRESSION
            ChangeApplyRejectionDocument.SEMANTIC_DELTA_REJECTED -> ChangeApplyRejection.SEMANTIC_DELTA_REJECTED
        }
    )

internal fun ChangeRecoverResult.toSerializableDocument(): ChangeRecoverResultDocument =
    ChangeRecoverResultDocument(state.toSerializableDocument())

/**
 * Proof transition: `ChangeRecoverResultDocument -> ChangeRecoverResult`.
 *
 * Establishes one closed recovery state. This generated enum conversion cannot reject; raw state text never leaves the
 * generated document decoder.
 */
internal fun ChangeRecoverResultDocument.toContract(): WireDocumentConversion<ChangeRecoverResult> =
    WireDocumentConversion.Converted(ChangeRecoverResult(state.toContractValue()))

private fun ChangeRecoveryDocumentState.toSerializableDocument(): ChangeRecoveryStateDocument =
    when (this) {
        ChangeRecoveryDocumentState.PRIOR_STATE -> ChangeRecoveryStateDocument.PRIOR_STATE
        ChangeRecoveryDocumentState.ROLLED_BACK -> ChangeRecoveryStateDocument.ROLLED_BACK
        ChangeRecoveryDocumentState.RECOVERY_REQUIRED -> ChangeRecoveryStateDocument.RECOVERY_REQUIRED
    }

private fun ChangeRecoveryStateDocument.toContractValue(): ChangeRecoveryDocumentState =
    when (this) {
        ChangeRecoveryStateDocument.PRIOR_STATE -> ChangeRecoveryDocumentState.PRIOR_STATE
        ChangeRecoveryStateDocument.ROLLED_BACK -> ChangeRecoveryDocumentState.ROLLED_BACK
        ChangeRecoveryStateDocument.RECOVERY_REQUIRED -> ChangeRecoveryDocumentState.RECOVERY_REQUIRED
    }

internal fun ChangeRecoverQualification.toSerializableDocument(): ChangeRecoverQualificationDocument =
    when (this) {
        ChangeRecoverQualification.MANUAL_RECOVERY_REQUIRED ->
            ChangeRecoverQualificationDocument.MANUAL_RECOVERY_REQUIRED
    }

internal fun ChangeRecoverQualificationDocument.toContract(): WireDocumentConversion<ChangeRecoverQualification> =
    WireDocumentConversion.Converted(
        when (this) {
            ChangeRecoverQualificationDocument.MANUAL_RECOVERY_REQUIRED ->
                ChangeRecoverQualification.MANUAL_RECOVERY_REQUIRED
        }
    )

internal fun ChangeRecoverRejection.toSerializableDocument(): ChangeRecoverRejectionDocument =
    when (this) {
        ChangeRecoverRejection.PLAN_NOT_FOUND -> ChangeRecoverRejectionDocument.PLAN_NOT_FOUND
        ChangeRecoverRejection.JOURNAL_UNAVAILABLE -> ChangeRecoverRejectionDocument.JOURNAL_UNAVAILABLE
        ChangeRecoverRejection.RECOVERY_FAILED -> ChangeRecoverRejectionDocument.RECOVERY_FAILED
    }

internal fun ChangeRecoverRejectionDocument.toContract(): WireDocumentConversion<ChangeRecoverRejection> =
    WireDocumentConversion.Converted(
        when (this) {
            ChangeRecoverRejectionDocument.PLAN_NOT_FOUND -> ChangeRecoverRejection.PLAN_NOT_FOUND
            ChangeRecoverRejectionDocument.JOURNAL_UNAVAILABLE -> ChangeRecoverRejection.JOURNAL_UNAVAILABLE
            ChangeRecoverRejectionDocument.RECOVERY_FAILED -> ChangeRecoverRejection.RECOVERY_FAILED
        }
    )

internal fun ChangePlanResult.toSerializableDocument(): ChangePlanResultDocument =
    ChangePlanResultDocument(
        planIdentity.value,
        changes.entries.map(ChangeFilePreview::toSerializableDocument),
    )

/**
 * Proof transition: `ChangePlanResultDocument -> ChangePlanResult`.
 *
 * Establishes a refined plan identity. [WireDocumentConversion.Rejected] is the closed expected failure. Raw result
 * text may be extracted only in this wire adapter.
 */
internal fun ChangePlanResultDocument.toContract(): WireDocumentConversion<ChangePlanResult> =
    combineConverted(
        planIdentity.refineChangeProtocolText(),
        changes.toContract(),
        ::ChangePlanResult,
    )

private fun ChangeFilePreview.toSerializableDocument(): ChangeFilePreviewDocument =
    ChangeFilePreviewDocument(path.value, kind.toSerializableDocument(), diff.value)

private fun ChangeFilePreviewKind.toSerializableDocument(): ChangeFilePreviewKindDocument =
    when (this) {
        ChangeFilePreviewKind.ADD -> ChangeFilePreviewKindDocument.ADD
        ChangeFilePreviewKind.DELETE -> ChangeFilePreviewKindDocument.DELETE
        ChangeFilePreviewKind.UPDATE -> ChangeFilePreviewKindDocument.UPDATE
    }

private fun ChangeFilePreviewDocument.toContract(): WireDocumentConversion<ChangeFilePreview> =
    combineConverted(
        ChangePreviewPath.parse(path).toWireDocumentConversion(),
        ChangePreviewDiff.parse(diff).toWireDocumentConversion(),
    ) { admittedPath, admittedDiff ->
        ChangeFilePreview(admittedPath, kind.toContract(), admittedDiff)
    }

private fun ChangeFilePreviewKindDocument.toContract(): ChangeFilePreviewKind =
    when (this) {
        ChangeFilePreviewKindDocument.ADD -> ChangeFilePreviewKind.ADD
        ChangeFilePreviewKindDocument.DELETE -> ChangeFilePreviewKind.DELETE
        ChangeFilePreviewKindDocument.UPDATE -> ChangeFilePreviewKind.UPDATE
    }

private fun List<ChangeFilePreviewDocument>.toContract(): WireDocumentConversion<ChangeFilePreviewSet> =
    convertEach(ChangeFilePreviewDocument::toContract).flatMapConverted { changes ->
        ChangeFilePreviewSet.admit(changes).toWireDocumentConversion()
    }

internal fun ChangePlanQualification.toSerializableDocument(): ChangePlanQualificationDocument =
    when (this) {
        ChangePlanQualification.OPTIONAL_EVIDENCE_INCOMPLETE ->
            ChangePlanQualificationDocument.OPTIONAL_EVIDENCE_INCOMPLETE
    }

internal fun ChangePlanQualificationDocument.toContract(): WireDocumentConversion<ChangePlanQualification> =
    WireDocumentConversion.Converted(
        when (this) {
            ChangePlanQualificationDocument.OPTIONAL_EVIDENCE_INCOMPLETE ->
                ChangePlanQualification.OPTIONAL_EVIDENCE_INCOMPLETE
        }
    )

internal fun ChangePlanRejection.toSerializableDocument(): ChangePlanRejectionDocument =
    when (this) {
        ChangePlanRejection.UNSUPPORTED_HOSTED_INTENT -> ChangePlanRejectionDocument.UNSUPPORTED_HOSTED_INTENT
        ChangePlanRejection.WORKSPACE_NOT_READY -> ChangePlanRejectionDocument.WORKSPACE_NOT_READY
        ChangePlanRejection.EXACT_SYMBOL_REQUIRED -> ChangePlanRejectionDocument.EXACT_SYMBOL_REQUIRED
        ChangePlanRejection.EDITABLE_TARGET_REQUIRED -> ChangePlanRejectionDocument.EDITABLE_TARGET_REQUIRED
        ChangePlanRejection.RELATION_READ_REQUIRED -> ChangePlanRejectionDocument.RELATION_READ_REQUIRED
        ChangePlanRejection.REQUIRED_TRAVERSAL_INCOMPLETE -> ChangePlanRejectionDocument.REQUIRED_TRAVERSAL_INCOMPLETE
        ChangePlanRejection.DIAGNOSTIC_CHECK_REQUIRED -> ChangePlanRejectionDocument.DIAGNOSTIC_CHECK_REQUIRED
        ChangePlanRejection.RECOVERY_REQUIRED -> ChangePlanRejectionDocument.RECOVERY_REQUIRED
        ChangePlanRejection.INTENT_REJECTED -> ChangePlanRejectionDocument.INTENT_REJECTED
        ChangePlanRejection.FUNCTION_TARGET_REQUIRED -> ChangePlanRejectionDocument.FUNCTION_TARGET_REQUIRED
        ChangePlanRejection.BLOCK_BODY_REQUIRED -> ChangePlanRejectionDocument.BLOCK_BODY_REQUIRED
        ChangePlanRejection.FUNCTION_BODY_ABSENT -> ChangePlanRejectionDocument.FUNCTION_BODY_ABSENT
        ChangePlanRejection.INLINE_FUNCTION_UNSUPPORTED -> ChangePlanRejectionDocument.INLINE_FUNCTION_UNSUPPORTED
        ChangePlanRejection.CONTRACT_FUNCTION_UNSUPPORTED -> ChangePlanRejectionDocument.CONTRACT_FUNCTION_UNSUPPORTED
        ChangePlanRejection.BODY_SYNTAX_REJECTED -> ChangePlanRejectionDocument.BODY_SYNTAX_REJECTED
        ChangePlanRejection.DECLARATION_SYNTAX_REJECTED -> ChangePlanRejectionDocument.DECLARATION_SYNTAX_REJECTED
        ChangePlanRejection.TOP_LEVEL_TARGET_REQUIRED -> ChangePlanRejectionDocument.TOP_LEVEL_TARGET_REQUIRED
        ChangePlanRejection.CLASS_BODY_REQUIRED -> ChangePlanRejectionDocument.CLASS_BODY_REQUIRED
        ChangePlanRejection.KOTLIN_TARGET_REQUIRED -> ChangePlanRejectionDocument.KOTLIN_TARGET_REQUIRED
        ChangePlanRejection.GENERATED_TARGET -> ChangePlanRejectionDocument.GENERATED_TARGET
        ChangePlanRejection.TARGET_UNAVAILABLE -> ChangePlanRejectionDocument.TARGET_UNAVAILABLE
        ChangePlanRejection.TARGET_READ_ONLY -> ChangePlanRejectionDocument.TARGET_READ_ONLY
        ChangePlanRejection.WORKSPACE_CHANGED -> ChangePlanRejectionDocument.WORKSPACE_CHANGED
        ChangePlanRejection.SOURCE_CHANGED -> ChangePlanRejectionDocument.SOURCE_CHANGED
        ChangePlanRejection.COMPILER_UNAVAILABLE -> ChangePlanRejectionDocument.COMPILER_UNAVAILABLE
    }

internal fun ChangePlanRejectionDocument.toContract(): WireDocumentConversion<ChangePlanRejection> =
    WireDocumentConversion.Converted(
        when (this) {
            ChangePlanRejectionDocument.UNSUPPORTED_HOSTED_INTENT -> ChangePlanRejection.UNSUPPORTED_HOSTED_INTENT
            ChangePlanRejectionDocument.WORKSPACE_NOT_READY -> ChangePlanRejection.WORKSPACE_NOT_READY
            ChangePlanRejectionDocument.EXACT_SYMBOL_REQUIRED -> ChangePlanRejection.EXACT_SYMBOL_REQUIRED
            ChangePlanRejectionDocument.EDITABLE_TARGET_REQUIRED -> ChangePlanRejection.EDITABLE_TARGET_REQUIRED
            ChangePlanRejectionDocument.RELATION_READ_REQUIRED -> ChangePlanRejection.RELATION_READ_REQUIRED
            ChangePlanRejectionDocument.REQUIRED_TRAVERSAL_INCOMPLETE ->
                ChangePlanRejection.REQUIRED_TRAVERSAL_INCOMPLETE
            ChangePlanRejectionDocument.DIAGNOSTIC_CHECK_REQUIRED -> ChangePlanRejection.DIAGNOSTIC_CHECK_REQUIRED
            ChangePlanRejectionDocument.RECOVERY_REQUIRED -> ChangePlanRejection.RECOVERY_REQUIRED
            ChangePlanRejectionDocument.INTENT_REJECTED -> ChangePlanRejection.INTENT_REJECTED
            ChangePlanRejectionDocument.FUNCTION_TARGET_REQUIRED -> ChangePlanRejection.FUNCTION_TARGET_REQUIRED
            ChangePlanRejectionDocument.BLOCK_BODY_REQUIRED -> ChangePlanRejection.BLOCK_BODY_REQUIRED
            ChangePlanRejectionDocument.FUNCTION_BODY_ABSENT -> ChangePlanRejection.FUNCTION_BODY_ABSENT
            ChangePlanRejectionDocument.INLINE_FUNCTION_UNSUPPORTED -> ChangePlanRejection.INLINE_FUNCTION_UNSUPPORTED
            ChangePlanRejectionDocument.CONTRACT_FUNCTION_UNSUPPORTED ->
                ChangePlanRejection.CONTRACT_FUNCTION_UNSUPPORTED
            ChangePlanRejectionDocument.BODY_SYNTAX_REJECTED -> ChangePlanRejection.BODY_SYNTAX_REJECTED
            ChangePlanRejectionDocument.DECLARATION_SYNTAX_REJECTED -> ChangePlanRejection.DECLARATION_SYNTAX_REJECTED
            ChangePlanRejectionDocument.TOP_LEVEL_TARGET_REQUIRED -> ChangePlanRejection.TOP_LEVEL_TARGET_REQUIRED
            ChangePlanRejectionDocument.CLASS_BODY_REQUIRED -> ChangePlanRejection.CLASS_BODY_REQUIRED
            ChangePlanRejectionDocument.KOTLIN_TARGET_REQUIRED -> ChangePlanRejection.KOTLIN_TARGET_REQUIRED
            ChangePlanRejectionDocument.GENERATED_TARGET -> ChangePlanRejection.GENERATED_TARGET
            ChangePlanRejectionDocument.TARGET_UNAVAILABLE -> ChangePlanRejection.TARGET_UNAVAILABLE
            ChangePlanRejectionDocument.TARGET_READ_ONLY -> ChangePlanRejection.TARGET_READ_ONLY
            ChangePlanRejectionDocument.WORKSPACE_CHANGED -> ChangePlanRejection.WORKSPACE_CHANGED
            ChangePlanRejectionDocument.SOURCE_CHANGED -> ChangePlanRejection.SOURCE_CHANGED
            ChangePlanRejectionDocument.COMPILER_UNAVAILABLE -> ChangePlanRejection.COMPILER_UNAVAILABLE
        }
    )

/**
 * Proof transition: `String -> WireDocumentConversion<ProtocolText>` for a generated field.
 *
 * Establishes bounded non-blank protocol text. [WireDocumentConversion.Rejected] is the closed expected failure. Raw
 * strings may be extracted only here.
 */
internal fun String.refineChangeProtocolText(): WireDocumentConversion<ProtocolText> =
    ProtocolText.parse(this).toWireDocumentConversion()

internal fun ChangeApplyUnverifiedReason.toSerializableDocument(): ChangeApplyUnverifiedReasonDocument =
    when (this) {
        ChangeApplyUnverifiedReason.VERIFICATION_UNAVAILABLE ->
            ChangeApplyUnverifiedReasonDocument.VERIFICATION_UNAVAILABLE
        ChangeApplyUnverifiedReason.ORIGINAL_OWNER_MISMATCH ->
            ChangeApplyUnverifiedReasonDocument.ORIGINAL_OWNER_MISMATCH
        ChangeApplyUnverifiedReason.MODEL_MOVED -> ChangeApplyUnverifiedReasonDocument.MODEL_MOVED
        ChangeApplyUnverifiedReason.CURRENT_STATE_UNAVAILABLE ->
            ChangeApplyUnverifiedReasonDocument.CURRENT_STATE_UNAVAILABLE
        ChangeApplyUnverifiedReason.SOURCE_POSTIMAGE_MISMATCH ->
            ChangeApplyUnverifiedReasonDocument.SOURCE_POSTIMAGE_MISMATCH
        ChangeApplyUnverifiedReason.COMPILER_OBSERVATION_REJECTED ->
            ChangeApplyUnverifiedReasonDocument.COMPILER_OBSERVATION_REJECTED
        ChangeApplyUnverifiedReason.RELATION_EVIDENCE_REJECTED ->
            ChangeApplyUnverifiedReasonDocument.RELATION_EVIDENCE_REJECTED
        ChangeApplyUnverifiedReason.TRAVERSAL_EVIDENCE_REJECTED ->
            ChangeApplyUnverifiedReasonDocument.TRAVERSAL_EVIDENCE_REJECTED
        ChangeApplyUnverifiedReason.DIAGNOSTIC_EVIDENCE_REJECTED ->
            ChangeApplyUnverifiedReasonDocument.DIAGNOSTIC_EVIDENCE_REJECTED
        ChangeApplyUnverifiedReason.SEMANTIC_DELTA_REJECTED ->
            ChangeApplyUnverifiedReasonDocument.SEMANTIC_DELTA_REJECTED
        ChangeApplyUnverifiedReason.RECEIPT_REJECTED -> ChangeApplyUnverifiedReasonDocument.RECEIPT_REJECTED
        ChangeApplyUnverifiedReason.RECEIPT_PERSISTENCE_FAILED ->
            ChangeApplyUnverifiedReasonDocument.RECEIPT_PERSISTENCE_FAILED
    }

internal fun ChangeApplyUnverifiedReasonDocument.toContract(): ChangeApplyUnverifiedReason =
    when (this) {
        ChangeApplyUnverifiedReasonDocument.VERIFICATION_UNAVAILABLE ->
            ChangeApplyUnverifiedReason.VERIFICATION_UNAVAILABLE
        ChangeApplyUnverifiedReasonDocument.ORIGINAL_OWNER_MISMATCH ->
            ChangeApplyUnverifiedReason.ORIGINAL_OWNER_MISMATCH
        ChangeApplyUnverifiedReasonDocument.MODEL_MOVED -> ChangeApplyUnverifiedReason.MODEL_MOVED
        ChangeApplyUnverifiedReasonDocument.CURRENT_STATE_UNAVAILABLE ->
            ChangeApplyUnverifiedReason.CURRENT_STATE_UNAVAILABLE
        ChangeApplyUnverifiedReasonDocument.SOURCE_POSTIMAGE_MISMATCH ->
            ChangeApplyUnverifiedReason.SOURCE_POSTIMAGE_MISMATCH
        ChangeApplyUnverifiedReasonDocument.COMPILER_OBSERVATION_REJECTED ->
            ChangeApplyUnverifiedReason.COMPILER_OBSERVATION_REJECTED
        ChangeApplyUnverifiedReasonDocument.RELATION_EVIDENCE_REJECTED ->
            ChangeApplyUnverifiedReason.RELATION_EVIDENCE_REJECTED
        ChangeApplyUnverifiedReasonDocument.TRAVERSAL_EVIDENCE_REJECTED ->
            ChangeApplyUnverifiedReason.TRAVERSAL_EVIDENCE_REJECTED
        ChangeApplyUnverifiedReasonDocument.DIAGNOSTIC_EVIDENCE_REJECTED ->
            ChangeApplyUnverifiedReason.DIAGNOSTIC_EVIDENCE_REJECTED
        ChangeApplyUnverifiedReasonDocument.SEMANTIC_DELTA_REJECTED ->
            ChangeApplyUnverifiedReason.SEMANTIC_DELTA_REJECTED
        ChangeApplyUnverifiedReasonDocument.RECEIPT_REJECTED -> ChangeApplyUnverifiedReason.RECEIPT_REJECTED
        ChangeApplyUnverifiedReasonDocument.RECEIPT_PERSISTENCE_FAILED ->
            ChangeApplyUnverifiedReason.RECEIPT_PERSISTENCE_FAILED
    }

internal fun ChangeApplyRecoveryReason.toSerializableDocument(): ChangeApplyRecoveryReasonDocument =
    when (this) {
        ChangeApplyRecoveryReason.WRITE_OUTCOME_UNKNOWN -> ChangeApplyRecoveryReasonDocument.WRITE_OUTCOME_UNKNOWN
        ChangeApplyRecoveryReason.POST_WRITE_OBSERVATION_UNAVAILABLE ->
            ChangeApplyRecoveryReasonDocument.POST_WRITE_OBSERVATION_UNAVAILABLE
        ChangeApplyRecoveryReason.ATTEMPT_INTERRUPTED -> ChangeApplyRecoveryReasonDocument.ATTEMPT_INTERRUPTED
        ChangeApplyRecoveryReason.DURABILITY_REJECTED -> ChangeApplyRecoveryReasonDocument.DURABILITY_REJECTED
    }

internal fun ChangeApplyRecoveryReasonDocument.toContract(): ChangeApplyRecoveryReason =
    when (this) {
        ChangeApplyRecoveryReasonDocument.WRITE_OUTCOME_UNKNOWN -> ChangeApplyRecoveryReason.WRITE_OUTCOME_UNKNOWN
        ChangeApplyRecoveryReasonDocument.POST_WRITE_OBSERVATION_UNAVAILABLE ->
            ChangeApplyRecoveryReason.POST_WRITE_OBSERVATION_UNAVAILABLE
        ChangeApplyRecoveryReasonDocument.ATTEMPT_INTERRUPTED -> ChangeApplyRecoveryReason.ATTEMPT_INTERRUPTED
        ChangeApplyRecoveryReasonDocument.DURABILITY_REJECTED -> ChangeApplyRecoveryReason.DURABILITY_REJECTED
    }

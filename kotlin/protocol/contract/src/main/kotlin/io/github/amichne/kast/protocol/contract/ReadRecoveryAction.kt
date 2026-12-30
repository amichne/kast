package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.Serializable

/** A direction derived from a finite rejection; it grants no retry, refresh, or mutation capability. */
@Serializable
enum class ReadRecoveryAction {
    REACQUIRE_AUTHORITY,
    RESTART_READ,
    CORRECT_REQUEST,
    ADJUST_BUDGET_OR_SCOPE,
    WAIT_FOR_WORKSPACE,
    /** Source on disk lies outside the imported model; import (sync) the workspace's build model again. */
    REIMPORT_WORKSPACE,
    WAIT_FOR_CHECKPOINT,
    SAVE_SOURCE,
    /** Retained rows of an unproven answer are available. Read them with the issued `nextQuery` as a partial answer. */
    READ_RETAINED_RESULT,
    /**
     * The run accepts only a complete answer and stopped before a read that it knew could not be complete. Send the
     * same request again with `acceptedCompleteness` set to `PARTIAL` to read its confirmed rows as a partial answer.
     */
    RERUN_ACCEPTING_PARTIAL,
    REPORT_FAILURE,
}

fun SourceReadFailure.recoveryAction(): ReadRecoveryAction =
    when (val rejection = reason()) {
        is SourceReadFailureDetail.RequestRejected -> ReadRecoveryAction.CORRECT_REQUEST
        is SourceReadFailureDetail.ReferenceRejected -> rejection.reason.recoveryAction()
        is SourceReadFailureDetail.InternalContractFailure -> ReadRecoveryAction.REPORT_FAILURE
        SourceReadRejection.WORKSPACE_NOT_READY -> ReadRecoveryAction.WAIT_FOR_WORKSPACE
        SourceReadRejection.WORKSPACE_ROOT_MISMATCH,
        SourceReadRejection.STALE_GENERATION,
        SourceReadRejection.SOURCE_STATE_MISMATCH,
        SourceReadRejection.CANDIDATE_STALE,
        SourceReadRejection.SOURCE_SELECTOR_STALE,
        SourceReadRejection.SOURCE_SNAPSHOT_MISMATCH,
        SourceReadRejection.SOURCE_UNAVAILABLE,
        SourceReadRejection.ANCHOR_NOT_FOUND -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReadRejection.DOCUMENT_DIRTY,
        SourceReadRejection.PSI_DOCUMENT_UNCOMMITTED -> ReadRecoveryAction.SAVE_SOURCE
        SourceReadRejection.OUTSIDE_SOURCE_SCOPE,
        SourceReadRejection.AMBIGUOUS_ANCHOR,
        SourceReadRejection.REGION_NOT_APPLICABLE,
        SourceReadRejection.REGION_ABSENT,
        SourceReadRejection.CONTINUATION_REQUEST_MISMATCH -> ReadRecoveryAction.CORRECT_REQUEST
        SourceReadRejection.COMPILER_ANALYSIS_UNAVAILABLE,
        SourceReadRejection.CONTRACT_VIOLATION -> ReadRecoveryAction.REPORT_FAILURE
        SourceReadRejection.CONTINUATION_UNAVAILABLE -> ReadRecoveryAction.RESTART_READ
        SourceReadRejection.CONTINUATION_IN_USE -> ReadRecoveryAction.WAIT_FOR_CHECKPOINT
        SourceReadRejection.CONTINUATION_CAPACITY_EXCEEDED -> ReadRecoveryAction.ADJUST_BUDGET_OR_SCOPE
    }

fun QueryRunFailure.recoveryAction(): ReadRecoveryAction =
    when (val rejection = reason()) {
        QueryRunRejection.WorkspaceNotReady -> ReadRecoveryAction.WAIT_FOR_WORKSPACE
        is QueryRunRejection.CompletionUnsupported -> ReadRecoveryAction.CORRECT_REQUEST
        is QueryRunRejection.CompletionUnproven -> rejection.recoveryAction()
        is QueryRunRejection.ReferenceRejected -> rejection.reason.recoveryAction()
        is QueryRunRejection.StepReferenceRejected -> rejection.reason.recoveryAction()
        is QueryRunRejection.SourceRejected -> ReadRecoveryAction.CORRECT_REQUEST
        is QueryRunRejection.DeclarationKeyRejected -> rejection.reason.recoveryAction()
        is QueryRunRejection.ImpactSourceRejected -> rejection.cause.recoveryAction()
        is QueryRunRejection.ImpactExecutionRejected -> ReadRecoveryAction.REPORT_FAILURE
        is QueryRunRejection.ImpactPresentationRejected ->
            if (rejection.cause is ImpactPresentationFailureDocument.Collection)
                ReadRecoveryAction.ADJUST_BUDGET_OR_SCOPE
            else ReadRecoveryAction.REPORT_FAILURE
        is QueryRunRejection.ExecutionRejected -> rejection.reason.recoveryAction()
        is QueryRunRejection.DeclaredEffectSetRejected -> rejection.cause.recoveryAction()
    }

private fun DeclarationKeyRejectionReason.recoveryAction(): ReadRecoveryAction =
    when (this) {
        DeclarationKeyRejectionReason.NOT_FOUND,
        DeclarationKeyRejectionReason.SCOPE_WITHOUT_LIBRARIES,
        DeclarationKeyRejectionReason.DECLARATION_WITHOUT_KEY,
        DeclarationKeyRejectionReason.AMBIGUOUS -> ReadRecoveryAction.CORRECT_REQUEST
        DeclarationKeyRejectionReason.SEARCH_INCOMPLETE -> ReadRecoveryAction.ADJUST_BUDGET_OR_SCOPE
    }

private fun QueryDeclaredEffectSetFailureDocument.recoveryAction(): ReadRecoveryAction =
    when (this) {
        is QueryDeclaredEffectSetFailureDocument.Unreadable,
        is QueryDeclaredEffectSetFailureDocument.PatternUnreadable -> ReadRecoveryAction.REPORT_FAILURE
        is QueryDeclaredEffectSetFailureDocument.ManifestMissing,
        is QueryDeclaredEffectSetFailureDocument.LegacyManifest,
        is QueryDeclaredEffectSetFailureDocument.Oversized,
        is QueryDeclaredEffectSetFailureDocument.TooManyRules,
        is QueryDeclaredEffectSetFailureDocument.Malformed,
        is QueryDeclaredEffectSetFailureDocument.UnknownFormat,
        is QueryDeclaredEffectSetFailureDocument.RetiredFormat,
        is QueryDeclaredEffectSetFailureDocument.InvalidPattern,
        is QueryDeclaredEffectSetFailureDocument.OutsideWorkspace,
        is QueryDeclaredEffectSetFailureDocument.UnmatchedPattern,
        QueryDeclaredEffectSetFailureDocument.TooManySets,
        is QueryDeclaredEffectSetFailureDocument.DuplicateSetId,
        is QueryDeclaredEffectSetFailureDocument.DuplicateRuleId,
        is QueryDeclaredEffectSetFailureDocument.UnknownSetId,
        is QueryDeclaredEffectSetFailureDocument.RuleUnresolved,
        is QueryDeclaredEffectSetFailureDocument.RuleAmbiguous,
        is QueryDeclaredEffectSetFailureDocument.RuleCandidateLimit,
        is QueryDeclaredEffectSetFailureDocument.RuleParameterOutOfRange,
        is QueryDeclaredEffectSetFailureDocument.RuleTargetDuplicate -> ReadRecoveryAction.CORRECT_REQUEST
        QueryDeclaredEffectSetFailureDocument.RuleBindingUnavailable -> ReadRecoveryAction.RESTART_READ
    }

private fun QueryExecutionRejectionDocument.recoveryAction(): ReadRecoveryAction =
    when (this) {
        QueryExecutionRejectionDocument.CONTINUATION_UNAVAILABLE,
        QueryExecutionRejectionDocument.CONTINUATION_OWNER_RETIRED,
        QueryExecutionRejectionDocument.CONTINUATION_CLAIM_UNAVAILABLE,
        QueryExecutionRejectionDocument.CONTINUATION_EXPIRED,
        QueryExecutionRejectionDocument.CONTINUATION_EVICTED,
        QueryExecutionRejectionDocument.CONTINUATION_DEPENDENCY_UNAVAILABLE,
        QueryExecutionRejectionDocument.CONTINUATION_STALE_BASIS,
        QueryExecutionRejectionDocument.RESULT_UNAVAILABLE,
        QueryExecutionRejectionDocument.RESULT_STALE_BASIS -> ReadRecoveryAction.RESTART_READ
        QueryExecutionRejectionDocument.CONTINUATION_MISMATCH,
        QueryExecutionRejectionDocument.RESULT_CURSOR_OUT_OF_RANGE,
        QueryExecutionRejectionDocument.EVIDENCE_CURSOR_OUT_OF_RANGE,
        QueryExecutionRejectionDocument.RESULT_ROW_UNAVAILABLE,
        QueryExecutionRejectionDocument.RESULT_FIELD_UNAVAILABLE,
        QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE,
        QueryExecutionRejectionDocument.UNKNOWN_BINDING_NAME,
        QueryExecutionRejectionDocument.OUTPUT_KIND_MISMATCH,
        QueryExecutionRejectionDocument.REQUEST_REJECTED,
        QueryExecutionRejectionDocument.DISCOVERY_SOURCE_SET_NOT_IN_MODEL,
        QueryExecutionRejectionDocument.DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
        QueryExecutionRejectionDocument.DISCOVERY_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS,
        QueryExecutionRejectionDocument.DISCOVERY_DIRECTORY_ABSENT,
        QueryExecutionRejectionDocument.DISCOVERY_NAME_COMPILER_GENERATED,
        QueryExecutionRejectionDocument.RELATION_SEED_EMPTY,
        QueryExecutionRejectionDocument.PREDICATE_CLASS_ABSENT,
        QueryExecutionRejectionDocument.PREDICATE_CLASS_NOT_CANONICAL,
        QueryExecutionRejectionDocument.BUDGET_REJECTED -> ReadRecoveryAction.CORRECT_REQUEST
        QueryExecutionRejectionDocument.DISCOVERY_SOURCE_ROOT_NOT_IMPORTED -> ReadRecoveryAction.REIMPORT_WORKSPACE
        QueryExecutionRejectionDocument.CONTINUATION_IN_USE -> ReadRecoveryAction.WAIT_FOR_CHECKPOINT
        QueryExecutionRejectionDocument.CONTINUATION_CAPACITY_EXCEEDED,
        QueryExecutionRejectionDocument.TEXT_MATCH_LIMIT_EXCEEDED,
        QueryExecutionRejectionDocument.INVOCATION_TIME_LIMIT,
        QueryExecutionRejectionDocument.INVOCATION_WORK_LIMIT,
        QueryExecutionRejectionDocument.INVOCATION_RETAINED_BYTES_LIMIT -> ReadRecoveryAction.ADJUST_BUDGET_OR_SCOPE
        QueryExecutionRejectionDocument.REFERENCE_STALE -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryExecutionRejectionDocument.INVOCATION_CANCELLED,
        QueryExecutionRejectionDocument.DISCOVERY_REJECTED,
        QueryExecutionRejectionDocument.PREDICATE_CLASS_UNPROVEN,
        QueryExecutionRejectionDocument.PUBLISHED_PAGE_MISMATCH,
        QueryExecutionRejectionDocument.NON_ADVANCING_CONTINUATION,
        QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION -> ReadRecoveryAction.REPORT_FAILURE
    }

private fun QueryImpactSourceFailureDocument.recoveryAction(): ReadRecoveryAction =
    when (this) {
        is QueryImpactSourceFailureDocument.NativeRead -> failure.nativeRecoveryAction()
        is QueryImpactSourceFailureDocument.NativeProducerExecution -> failure.nativeRecoveryAction()
        is QueryImpactSourceFailureDocument.PeerProof -> cause.recoveryAction
        is QueryImpactSourceFailureDocument.Reference -> reason.recoveryAction()
        is QueryImpactSourceFailureDocument.Admission -> cause.recoveryAction
        is QueryImpactSourceFailureDocument.ProducerExecution -> cause.recoveryAction
    }

private fun ImpactNativeReadRejectionDocument.Operational.nativeRecoveryAction(): ReadRecoveryAction =
    when (this) {
        is ImpactNativeReadRejectionDocument.HostUnavailable ->
            when (prerequisite) {
                ImpactNativePrerequisiteDocument.INDEXES_UNAVAILABLE -> ReadRecoveryAction.WAIT_FOR_WORKSPACE
                ImpactNativePrerequisiteDocument.PROJECT_DISPOSED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
            }
        is ImpactNativeReadRejectionDocument.Unexpected,
        is ImpactNativeReadRejectionDocument.RelationRejected,
        is ImpactNativeReadRejectionDocument.PortUnconfigured -> ReadRecoveryAction.REPORT_FAILURE
    }

private fun SourceReferenceFailure.recoveryAction(): ReadRecoveryAction =
    when (this) {
        SourceReferenceFailure.REVALIDATION_WRONG_KIND -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.REVALIDATION_UNRETAINED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.REVALIDATION_EXPIRED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.REVALIDATION_CAPACITY -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.REVALIDATION_WORK_LIMIT_REACHED -> ReadRecoveryAction.ADJUST_BUDGET_OR_SCOPE
        SourceReferenceFailure.REVALIDATION_TIME_LIMIT_REACHED -> ReadRecoveryAction.ADJUST_BUDGET_OR_SCOPE
        SourceReferenceFailure.REVALIDATION_RETIRED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.REVALIDATION_CAPTURE_UNAVAILABLE -> ReadRecoveryAction.REPORT_FAILURE
        SourceReferenceFailure.REVALIDATION_WORKSPACE_MISMATCH -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.REVALIDATION_OWNER_MISMATCH -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.REVALIDATION_WORKSPACE_NOT_READY -> ReadRecoveryAction.WAIT_FOR_WORKSPACE
        SourceReferenceFailure.REVALIDATION_BASIS_MOVED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.REVALIDATION_CONTENT_CHANGED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.REVALIDATION_CONTENT_UNCOMMITTED -> ReadRecoveryAction.SAVE_SOURCE
        SourceReferenceFailure.REVALIDATION_SCOPE_REJECTED -> ReadRecoveryAction.CORRECT_REQUEST
        SourceReferenceFailure.REVALIDATION_DECLARATION_MISSING -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.REVALIDATION_UNSUPPORTED_DECLARATION -> ReadRecoveryAction.CORRECT_REQUEST
        SourceReferenceFailure.REVALIDATION_AMBIGUOUS -> ReadRecoveryAction.CORRECT_REQUEST
        SourceReferenceFailure.REVALIDATION_COMPILER_IDENTITY_CHANGED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.REVALIDATION_COMPILER_UNAVAILABLE -> ReadRecoveryAction.REPORT_FAILURE
        SourceReferenceFailure.WRONG_FAMILY -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.MALFORMED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.INVALID_PAYLOAD_ENCODING -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.PAYLOAD_DIGEST_MISMATCH -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.INVALID_DOCUMENT -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.FOREIGN_WORKSPACE -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.INCOMPATIBLE_AUTHORITY -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.STALE_AUTHORITY -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.UNSUPPORTED_VERSION -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.LIVE_AUTHORITY_REQUIRED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.UNAVAILABLE -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.TOKEN_TOO_LONG -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.SNAPSHOT_REJECTED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.SELECTOR_REJECTED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        SourceReferenceFailure.SELECTOR_TOO_DEEP -> ReadRecoveryAction.REACQUIRE_AUTHORITY
    }

internal fun QueryReferenceRejectionReason.recoveryAction(): ReadRecoveryAction =
    when (this) {
        QueryReferenceRejectionReason.REVALIDATION_WRONG_KIND -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.REVALIDATION_UNRETAINED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.REVALIDATION_EXPIRED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.REVALIDATION_CAPACITY -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.REVALIDATION_WORK_LIMIT_REACHED -> ReadRecoveryAction.ADJUST_BUDGET_OR_SCOPE
        QueryReferenceRejectionReason.REVALIDATION_TIME_LIMIT_REACHED -> ReadRecoveryAction.ADJUST_BUDGET_OR_SCOPE
        QueryReferenceRejectionReason.REVALIDATION_RETIRED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.REVALIDATION_CAPTURE_UNAVAILABLE -> ReadRecoveryAction.REPORT_FAILURE
        QueryReferenceRejectionReason.REVALIDATION_WORKSPACE_MISMATCH -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.REVALIDATION_OWNER_MISMATCH -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.REVALIDATION_WORKSPACE_NOT_READY -> ReadRecoveryAction.WAIT_FOR_WORKSPACE
        QueryReferenceRejectionReason.REVALIDATION_BASIS_MOVED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.REVALIDATION_CONTENT_CHANGED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.REVALIDATION_CONTENT_UNCOMMITTED -> ReadRecoveryAction.SAVE_SOURCE
        QueryReferenceRejectionReason.REVALIDATION_SCOPE_REJECTED -> ReadRecoveryAction.CORRECT_REQUEST
        QueryReferenceRejectionReason.REVALIDATION_DECLARATION_MISSING -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.REVALIDATION_UNSUPPORTED_DECLARATION -> ReadRecoveryAction.CORRECT_REQUEST
        QueryReferenceRejectionReason.REVALIDATION_AMBIGUOUS -> ReadRecoveryAction.CORRECT_REQUEST
        QueryReferenceRejectionReason.REVALIDATION_COMPILER_IDENTITY_CHANGED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.REVALIDATION_COMPILER_UNAVAILABLE -> ReadRecoveryAction.REPORT_FAILURE
        QueryReferenceRejectionReason.WRONG_KIND -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.MALFORMED -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.INCOMPATIBLE_WORKSPACE -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.STALE_GENERATION -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.STALE_AUTHORITY -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.INCOMPATIBLE_AUTHORITY -> ReadRecoveryAction.REACQUIRE_AUTHORITY
        QueryReferenceRejectionReason.INCOMPATIBLE_REFERENCE_VERSION -> ReadRecoveryAction.REACQUIRE_AUTHORITY
    }

package io.github.amichne.kast.protocol.contract

/**
 * Why a rejected read has no answer. The public shell gives each origin its own exit status, so a caller can tell a
 * request to correct from an answer that Kast could not prove.
 */
enum class ReadRejectionOrigin {
    /**
     * The request names something that Kast cannot use: a malformed or stale reference, or an absent path or result.
     */
    REQUEST,
    /** The request is usable, but Kast did not prove the answer. */
    PROOF,
}

fun SourceReadCause.rejectionOrigin(): ReadRejectionOrigin = recoveryAction().origin()

fun QueryReferenceRejectionReason.rejectionOrigin(): ReadRejectionOrigin = recoveryAction().origin()

/** A search that did not read or identify every declaration is not a fault of the key. */
fun DeclarationKeyRejectionReason.rejectionOrigin(): ReadRejectionOrigin =
    when (this) {
        DeclarationKeyRejectionReason.NOT_FOUND,
        DeclarationKeyRejectionReason.SCOPE_WITHOUT_LIBRARIES,
        DeclarationKeyRejectionReason.AMBIGUOUS -> ReadRejectionOrigin.REQUEST
        DeclarationKeyRejectionReason.SEARCH_INCOMPLETE,
        DeclarationKeyRejectionReason.DECLARATION_WITHOUT_KEY -> ReadRejectionOrigin.PROOF
    }

fun QueryExecutionRejectionDocument.rejectionOrigin(): ReadRejectionOrigin =
    when (this) {
        QueryExecutionRejectionDocument.RESULT_UNAVAILABLE,
        QueryExecutionRejectionDocument.RESULT_STALE_BASIS,
        QueryExecutionRejectionDocument.RESULT_ROW_UNAVAILABLE,
        QueryExecutionRejectionDocument.RESULT_CURSOR_OUT_OF_RANGE,
        QueryExecutionRejectionDocument.EVIDENCE_CURSOR_OUT_OF_RANGE,
        QueryExecutionRejectionDocument.RESULT_FIELD_UNAVAILABLE,
        QueryExecutionRejectionDocument.UNKNOWN_BINDING_NAME,
        QueryExecutionRejectionDocument.OUTPUT_KIND_MISMATCH,
        QueryExecutionRejectionDocument.CONTINUATION_UNAVAILABLE,
        QueryExecutionRejectionDocument.CONTINUATION_MISMATCH,
        QueryExecutionRejectionDocument.CONTINUATION_STALE_BASIS,
        QueryExecutionRejectionDocument.CONTINUATION_OWNER_RETIRED,
        QueryExecutionRejectionDocument.CONTINUATION_CLAIM_UNAVAILABLE,
        QueryExecutionRejectionDocument.CONTINUATION_EXPIRED,
        QueryExecutionRejectionDocument.CONTINUATION_EVICTED,
        QueryExecutionRejectionDocument.CONTINUATION_DEPENDENCY_UNAVAILABLE,
        QueryExecutionRejectionDocument.REQUEST_REJECTED,
        QueryExecutionRejectionDocument.DISCOVERY_SOURCE_SET_NOT_IN_MODEL,
        QueryExecutionRejectionDocument.DISCOVERY_DIRECTORY_OUTSIDE_SOURCE_ROOTS,
        QueryExecutionRejectionDocument.DISCOVERY_DIRECTORY_IN_EXCLUDED_SOURCE_ROOTS,
        QueryExecutionRejectionDocument.DISCOVERY_DIRECTORY_ABSENT,
        QueryExecutionRejectionDocument.DISCOVERY_NAME_COMPILER_GENERATED,
        QueryExecutionRejectionDocument.REFERENCE_STALE,
        QueryExecutionRejectionDocument.BUDGET_REJECTED,
        QueryExecutionRejectionDocument.PREDICATE_CLASS_ABSENT,
        QueryExecutionRejectionDocument.PREDICATE_CLASS_NOT_CANONICAL,
        QueryExecutionRejectionDocument.RELATION_SEED_EMPTY -> ReadRejectionOrigin.REQUEST
        QueryExecutionRejectionDocument.INVOCATION_TIME_LIMIT,
        QueryExecutionRejectionDocument.INVOCATION_WORK_LIMIT,
        QueryExecutionRejectionDocument.INVOCATION_RETAINED_BYTES_LIMIT,
        QueryExecutionRejectionDocument.INVOCATION_CANCELLED,
        QueryExecutionRejectionDocument.TEXT_MATCH_LIMIT_EXCEEDED,
        QueryExecutionRejectionDocument.RIGHT_INPUT_INCOMPLETE,
        QueryExecutionRejectionDocument.CONTINUATION_IN_USE,
        QueryExecutionRejectionDocument.CONTINUATION_CAPACITY_EXCEEDED,
        QueryExecutionRejectionDocument.PUBLISHED_PAGE_MISMATCH,
        QueryExecutionRejectionDocument.NON_ADVANCING_CONTINUATION,
        QueryExecutionRejectionDocument.DISCOVERY_REJECTED,
        QueryExecutionRejectionDocument.PREDICATE_CLASS_UNPROVEN,
        QueryExecutionRejectionDocument.DISCOVERY_SOURCE_ROOT_NOT_IMPORTED,
        QueryExecutionRejectionDocument.INTERNAL_CONTRACT_VIOLATION -> ReadRejectionOrigin.PROOF
    }

/** A rule binding that became unavailable during the read is not a fault of the selected set. */
fun QueryDeclaredEffectSetFailureDocument.rejectionOrigin(): ReadRejectionOrigin =
    when (this) {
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
        is QueryDeclaredEffectSetFailureDocument.RuleTargetDuplicate -> ReadRejectionOrigin.REQUEST
        is QueryDeclaredEffectSetFailureDocument.Unreadable,
        is QueryDeclaredEffectSetFailureDocument.PatternUnreadable,
        QueryDeclaredEffectSetFailureDocument.RuleBindingUnavailable -> ReadRejectionOrigin.PROOF
    }

/** A recipe that no call can satisfy is a fault of the request. A selection without proof is not. */
fun CallReplacementPlanRejection.rejectionOrigin(): ReadRejectionOrigin =
    when (this) {
        is CallReplacementPlanRejection.Recipe,
        is CallReplacementPlanRejection.DeclarationUnsupported -> ReadRejectionOrigin.REQUEST
        is CallReplacementPlanRejection.DeclarationKey -> reason.rejectionOrigin()
        is CallReplacementPlanRejection.SelectionIncomplete,
        is CallReplacementPlanRejection.SourceRootsNotImported,
        is CallReplacementPlanRejection.Read -> ReadRejectionOrigin.PROOF
    }

/** A profile and a path come from the caller. Only the state of the IDE is no fault of the request. */
fun InspectionRunRejection.rejectionOrigin(): ReadRejectionOrigin =
    when (this) {
        is InspectionRunRejection.Profile,
        is InspectionRunRejection.Scope -> ReadRejectionOrigin.REQUEST
        is InspectionRunRejection.Read -> ReadRejectionOrigin.PROOF
    }

fun ChangeCleanupRejection.rejectionOrigin(): ReadRejectionOrigin =
    when (this) {
        is ChangeCleanupRejection.Inspection -> cause.rejectionOrigin()
        ChangeCleanupRejection.EarlierEditUnfinished,
        ChangeCleanupRejection.EditRecordsUnavailable,
        ChangeCleanupRejection.SourceChanged -> ReadRejectionOrigin.PROOF
    }

/** A file whose content only the user can judge is no fault of the request, and neither is an unreadable record. */
fun ChangeRestoreRejection.rejectionOrigin(): ReadRejectionOrigin =
    when (this) {
        is ChangeRestoreRejection.EditNotFound,
        is ChangeRestoreRejection.EditNotStarted,
        is ChangeRestoreRejection.EditEnded,
        is ChangeRestoreRejection.FileNotInEdit -> ReadRejectionOrigin.REQUEST
        is ChangeRestoreRejection.OtherEditUnfinished,
        is ChangeRestoreRejection.SeveralUnfinished,
        is ChangeRestoreRejection.DecisionRequired,
        is ChangeRestoreRejection.FileUnavailable,
        is ChangeRestoreRejection.WriteUnconfirmed,
        is ChangeRestoreRejection.RecordUnavailable,
        ChangeRestoreRejection.WorkspaceUnavailable -> ReadRejectionOrigin.PROOF
    }

/** An analysis that starts from an admitted source and then stops has no proof. Only the source itself is input. */
fun QueryImpactSourceFailureDocument.rejectionOrigin(): ReadRejectionOrigin =
    when (this) {
        is QueryImpactSourceFailureDocument.Reference -> reason.rejectionOrigin()
        is QueryImpactSourceFailureDocument.Admission -> cause.recoveryAction.origin()
        is QueryImpactSourceFailureDocument.NativeRead,
        is QueryImpactSourceFailureDocument.NativeProducerExecution,
        is QueryImpactSourceFailureDocument.PeerProof,
        is QueryImpactSourceFailureDocument.ProducerExecution -> ReadRejectionOrigin.PROOF
    }

fun DiagnosticCheckRejection.rejectionOrigin(): ReadRejectionOrigin =
    when (this) {
        DiagnosticCheckRejection.CONTINUATION_UNAVAILABLE,
        DiagnosticCheckRejection.CONTINUATION_REQUEST_MISMATCH,
        DiagnosticCheckRejection.STALE_CONTINUATION,
        DiagnosticCheckRejection.SCOPE_REJECTED,
        DiagnosticCheckRejection.SCOPE_EMPTY,
        DiagnosticCheckRejection.SCOPE_PATH_ABSENT -> ReadRejectionOrigin.REQUEST
        DiagnosticCheckRejection.PUBLICATION_OWNER_RETIRED,
        DiagnosticCheckRejection.PUBLICATION_CLAIM_UNAVAILABLE,
        DiagnosticCheckRejection.PUBLICATION_EXPIRED,
        DiagnosticCheckRejection.PUBLICATION_DEPENDENCY_UNAVAILABLE,
        DiagnosticCheckRejection.PUBLICATION_PAGE_MISMATCH,
        DiagnosticCheckRejection.PUBLICATION_NON_ADVANCING,
        DiagnosticCheckRejection.PUBLICATION_INVALID_FITTED_PAGE,
        DiagnosticCheckRejection.ENUMERATION_INDEX_MODE_UNSUPPORTED,
        DiagnosticCheckRejection.EXECUTION_TIME_GRANT_TOO_SMALL,
        DiagnosticCheckRejection.CONTINUATION_IN_USE,
        DiagnosticCheckRejection.CONTINUATION_CAPACITY_EXCEEDED,
        DiagnosticCheckRejection.ENUMERATION_WORK_GRANT_TOO_SMALL,
        DiagnosticCheckRejection.ENUMERATION_TIME_GRANT_TOO_SMALL,
        DiagnosticCheckRejection.ENUMERATION_RETENTION_EXCEEDED,
        DiagnosticCheckRejection.COMPILER_UNIT_GRANT_TOO_SMALL,
        DiagnosticCheckRejection.COMPILER_CONTRACT_VIOLATION,
        DiagnosticCheckRejection.WORKSPACE_INDEX_UNAVAILABLE,
        DiagnosticCheckRejection.WORKSPACE_ROOT_MISMATCH,
        DiagnosticCheckRejection.STALE_GENERATION,
        DiagnosticCheckRejection.OUTPUT_GRANT_TOO_SMALL,
        DiagnosticCheckRejection.WORKSPACE_NOT_READY,
        DiagnosticCheckRejection.SCOPE_LIMIT_EXCEEDED,
        DiagnosticCheckRejection.SCOPE_UNAVAILABLE -> ReadRejectionOrigin.PROOF
    }

/** A caller that must correct, reissue or restart sent a request that names nothing Kast can use now. */
private fun ReadRecoveryAction.origin(): ReadRejectionOrigin =
    when (this) {
        ReadRecoveryAction.CORRECT_REQUEST,
        ReadRecoveryAction.REACQUIRE_AUTHORITY,
        ReadRecoveryAction.RESTART_READ -> ReadRejectionOrigin.REQUEST
        ReadRecoveryAction.ADJUST_BUDGET_OR_SCOPE,
        ReadRecoveryAction.WAIT_FOR_WORKSPACE,
        ReadRecoveryAction.REIMPORT_WORKSPACE,
        ReadRecoveryAction.WAIT_FOR_CHECKPOINT,
        ReadRecoveryAction.SAVE_SOURCE,
        ReadRecoveryAction.READ_RETAINED_RESULT,
        ReadRecoveryAction.RERUN_ACCEPTING_PARTIAL,
        ReadRecoveryAction.REPORT_FAILURE -> ReadRejectionOrigin.PROOF
    }

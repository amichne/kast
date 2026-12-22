package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.change.contract.ChangePlanningFailure
import io.github.amichne.kast.change.contract.LiveAddDeclarationCompilationFailure
import io.github.amichne.kast.change.contract.LiveAddDeclarationPlanningFailure
import io.github.amichne.kast.change.contract.LiveReplaceBodyCompilationFailure
import io.github.amichne.kast.change.contract.LiveReplaceBodyPlanningFailure
import io.github.amichne.kast.change.contract.MutationTargetAdmissionFailure
import io.github.amichne.kast.protocol.contract.ChangePlanRejection

internal fun LiveReplaceBodyCompilationFailure.planRejection(): ChangePlanRejection =
    when (this) {
        LiveReplaceBodyCompilationFailure.AUTHORITY_MOVED -> ChangePlanRejection.WORKSPACE_CHANGED
        LiveReplaceBodyCompilationFailure.PROJECT_UNAVAILABLE -> ChangePlanRejection.WORKSPACE_NOT_READY
        LiveReplaceBodyCompilationFailure.TARGET_UNAVAILABLE -> ChangePlanRejection.TARGET_UNAVAILABLE
        LiveReplaceBodyCompilationFailure.TARGET_READ_ONLY -> ChangePlanRejection.TARGET_READ_ONLY
        LiveReplaceBodyCompilationFailure.TARGET_NOT_FUNCTION -> ChangePlanRejection.FUNCTION_TARGET_REQUIRED
        LiveReplaceBodyCompilationFailure.TARGET_INLINE -> ChangePlanRejection.INLINE_FUNCTION_UNSUPPORTED
        LiveReplaceBodyCompilationFailure.TARGET_WITHOUT_BODY -> ChangePlanRejection.FUNCTION_BODY_ABSENT
        LiveReplaceBodyCompilationFailure.TARGET_EXPRESSION_BODY -> ChangePlanRejection.BLOCK_BODY_REQUIRED
        LiveReplaceBodyCompilationFailure.TARGET_CONTRACT -> ChangePlanRejection.CONTRACT_FUNCTION_UNSUPPORTED
        LiveReplaceBodyCompilationFailure.BODY_REJECTED -> ChangePlanRejection.BODY_SYNTAX_REJECTED
        LiveReplaceBodyCompilationFailure.PREIMAGE_CHANGED -> ChangePlanRejection.SOURCE_CHANGED
        LiveReplaceBodyCompilationFailure.COMPILER_UNAVAILABLE -> ChangePlanRejection.COMPILER_UNAVAILABLE
    }

internal fun LiveAddDeclarationCompilationFailure.planRejection(): ChangePlanRejection =
    when (this) {
        LiveAddDeclarationCompilationFailure.AUTHORITY_MOVED -> ChangePlanRejection.WORKSPACE_CHANGED
        LiveAddDeclarationCompilationFailure.PROJECT_UNAVAILABLE -> ChangePlanRejection.WORKSPACE_NOT_READY
        LiveAddDeclarationCompilationFailure.TARGET_UNAVAILABLE -> ChangePlanRejection.TARGET_UNAVAILABLE
        LiveAddDeclarationCompilationFailure.TARGET_NOT_KOTLIN -> ChangePlanRejection.KOTLIN_TARGET_REQUIRED
        LiveAddDeclarationCompilationFailure.TARGET_NOT_TOP_LEVEL -> ChangePlanRejection.TOP_LEVEL_TARGET_REQUIRED
        LiveAddDeclarationCompilationFailure.TARGET_WITHOUT_BODY -> ChangePlanRejection.CLASS_BODY_REQUIRED
        LiveAddDeclarationCompilationFailure.TARGET_READ_ONLY -> ChangePlanRejection.TARGET_READ_ONLY
        LiveAddDeclarationCompilationFailure.DECLARATION_REJECTED -> ChangePlanRejection.DECLARATION_SYNTAX_REJECTED
        LiveAddDeclarationCompilationFailure.COMPILER_UNAVAILABLE -> ChangePlanRejection.COMPILER_UNAVAILABLE
    }

internal fun LiveReplaceBodyPlanningFailure.planRejection(): ChangePlanRejection =
    when (this) {
        is LiveReplaceBodyPlanningFailure.Target -> failure.planRejection()
        is LiveReplaceBodyPlanningFailure.Basis -> ChangePlanRejection.WORKSPACE_CHANGED
        is LiveReplaceBodyPlanningFailure.Preservation -> ChangePlanRejection.SOURCE_CHANGED
        LiveReplaceBodyPlanningFailure.UnsupportedTarget -> ChangePlanRejection.FUNCTION_TARGET_REQUIRED
    }

internal fun LiveAddDeclarationPlanningFailure.planRejection(): ChangePlanRejection =
    when (this) {
        is LiveAddDeclarationPlanningFailure.Target -> failure.planRejection()
        is LiveAddDeclarationPlanningFailure.Basis -> ChangePlanRejection.WORKSPACE_CHANGED
        is LiveAddDeclarationPlanningFailure.Evidence -> failure.planRejection()
    }

private fun MutationTargetAdmissionFailure.planRejection(): ChangePlanRejection =
    when (this) {
        MutationTargetAdmissionFailure.GENERATED_SOURCE_ROOT -> ChangePlanRejection.GENERATED_TARGET
        MutationTargetAdmissionFailure.STALE_STATE -> ChangePlanRejection.WORKSPACE_CHANGED
        MutationTargetAdmissionFailure.UNKNOWN_SOURCE_ROOT,
        MutationTargetAdmissionFailure.ESCAPED_TARGET,
        MutationTargetAdmissionFailure.AMBIGUOUS_OWNERSHIP,
        MutationTargetAdmissionFailure.WRONG_OWNER -> ChangePlanRejection.EDITABLE_TARGET_REQUIRED
    }

private fun ChangePlanningFailure.planRejection(): ChangePlanRejection =
    when (this) {
        ChangePlanningFailure.RELATION_EVIDENCE_REQUIRED,
        ChangePlanningFailure.RELATION_EVIDENCE_INCOMPLETE -> ChangePlanRejection.RELATION_READ_REQUIRED
        ChangePlanningFailure.TRAVERSAL_EVIDENCE_REQUIRED,
        ChangePlanningFailure.TRAVERSAL_EVIDENCE_INCOMPLETE -> ChangePlanRejection.REQUIRED_TRAVERSAL_INCOMPLETE
        ChangePlanningFailure.DIAGNOSTIC_EVIDENCE_REQUIRED,
        ChangePlanningFailure.DIAGNOSTIC_EVIDENCE_INCOMPLETE -> ChangePlanRejection.DIAGNOSTIC_CHECK_REQUIRED
        ChangePlanningFailure.EVIDENCE_LEASE_MISMATCH -> ChangePlanRejection.WORKSPACE_CHANGED
        ChangePlanningFailure.EVIDENCE_TARGET_MISMATCH -> ChangePlanRejection.INTENT_REJECTED
    }

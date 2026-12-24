package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.ChangeApplyUnverifiedReason
import io.github.amichne.kast.protocol.contract.ChangeBindingComparison
import io.github.amichne.kast.protocol.contract.ChangeBindingScope

internal fun ChangeBindingComparison.toSerializableDocument(): ChangeBindingComparisonDocument =
    when (this) {
        ChangeBindingComparison.NotRecorded -> ChangeBindingComparisonDocument.NotRecorded
        is ChangeBindingComparison.Compared ->
            ChangeBindingComparisonDocument.Compared(
                when (scope) {
                    ChangeBindingScope.WORKSPACE_SOURCES -> ChangeBindingScopeDocument.WORKSPACE_SOURCES
                }
            )
    }

internal fun ChangeBindingComparisonDocument.toContract(): ChangeBindingComparison =
    when (this) {
        ChangeBindingComparisonDocument.NotRecorded -> ChangeBindingComparison.NotRecorded
        is ChangeBindingComparisonDocument.Compared ->
            ChangeBindingComparison.Compared(
                when (scope) {
                    ChangeBindingScopeDocument.WORKSPACE_SOURCES -> ChangeBindingScope.WORKSPACE_SOURCES
                }
            )
    }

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
        ChangeApplyUnverifiedReason.BINDING_SCOPE_NOT_COVERED ->
            ChangeApplyUnverifiedReasonDocument.BINDING_SCOPE_NOT_COVERED
        ChangeApplyUnverifiedReason.EXISTING_BINDING_CAPTURED ->
            ChangeApplyUnverifiedReasonDocument.EXISTING_BINDING_CAPTURED
        ChangeApplyUnverifiedReason.BINDING_COMPARISON_UNSUPPORTED ->
            ChangeApplyUnverifiedReasonDocument.BINDING_COMPARISON_UNSUPPORTED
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
        ChangeApplyUnverifiedReasonDocument.BINDING_SCOPE_NOT_COVERED ->
            ChangeApplyUnverifiedReason.BINDING_SCOPE_NOT_COVERED
        ChangeApplyUnverifiedReasonDocument.EXISTING_BINDING_CAPTURED ->
            ChangeApplyUnverifiedReason.EXISTING_BINDING_CAPTURED
        ChangeApplyUnverifiedReasonDocument.BINDING_COMPARISON_UNSUPPORTED ->
            ChangeApplyUnverifiedReason.BINDING_COMPARISON_UNSUPPORTED
    }

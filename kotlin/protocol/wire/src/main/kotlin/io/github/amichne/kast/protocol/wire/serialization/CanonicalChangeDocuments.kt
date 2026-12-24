@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.ChangeCompilerErrorDocument
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

@Serializable
internal data class ChangePlanResultDocument(
    @SerialName("plan_identity") val planIdentity: String,
    val changes: List<ChangeFilePreviewDocument>,
)

@Serializable
internal data class ChangeFilePreviewDocument(
    val path: String,
    val kind: ChangeFilePreviewKindDocument,
    val diff: String,
)

@Serializable
internal enum class ChangeFilePreviewKindDocument {
    ADD,
    DELETE,
    UPDATE,
}

@Serializable
internal enum class ChangePlanQualificationDocument {
    OPTIONAL_EVIDENCE_INCOMPLETE
}

@Serializable
internal enum class ChangePlanRejectionDocument {
    UNSUPPORTED_HOSTED_INTENT,
    WORKSPACE_NOT_READY,
    EXACT_SYMBOL_REQUIRED,
    EDITABLE_TARGET_REQUIRED,
    RELATION_READ_REQUIRED,
    REQUIRED_TRAVERSAL_INCOMPLETE,
    DIAGNOSTIC_CHECK_REQUIRED,
    RECOVERY_REQUIRED,
    INTENT_REJECTED,
    FUNCTION_TARGET_REQUIRED,
    BLOCK_BODY_REQUIRED,
    FUNCTION_BODY_ABSENT,
    INLINE_FUNCTION_UNSUPPORTED,
    CONTRACT_FUNCTION_UNSUPPORTED,
    BODY_SYNTAX_REJECTED,
    DECLARATION_SYNTAX_REJECTED,
    TOP_LEVEL_TARGET_REQUIRED,
    CLASS_BODY_REQUIRED,
    KOTLIN_TARGET_REQUIRED,
    GENERATED_TARGET,
    TARGET_UNAVAILABLE,
    TARGET_READ_ONLY,
    WORKSPACE_CHANGED,
    SOURCE_CHANGED,
    COMPILER_UNAVAILABLE,
}

@Serializable
@JsonClassDiscriminator("state")
internal sealed interface ChangeApplyResultDocument {
    @Serializable
    @SerialName("VERIFIED")
    data class Verified(
        @SerialName("receipt_identity") val receiptIdentity: String,
        val changes: List<ChangeFilePreviewDocument>,
        @SerialName("binding_comparison") val bindingComparison: ChangeBindingComparisonDocument,
    ) : ChangeApplyResultDocument

    @Serializable
    @SerialName("VERIFIED_BODY")
    data class VerifiedBody(
        @SerialName("receipt_identity") val receiptIdentity: String,
        @SerialName("fresh_reference") val freshReference: String,
        val changes: List<ChangeFilePreviewDocument>,
    ) : ChangeApplyResultDocument

    @Serializable
    @SerialName("APPLIED_UNVERIFIED")
    data class AppliedUnverified(
        @SerialName("plan_identity") val planIdentity: String,
        val changes: List<ChangeFilePreviewDocument>,
        val reason: ChangeApplyUnverifiedReasonDocument,
    ) : ChangeApplyResultDocument

    @Serializable
    @SerialName("COMPILER_REJECTED")
    data class CompilerRejected(
        @SerialName("plan_identity") val planIdentity: String,
        val changes: List<ChangeFilePreviewDocument>,
        @SerialName("compiler_errors") val compilerErrors: List<ChangeCompilerErrorDocument>,
        @SerialName("compiler_error_count") val compilerErrorCount: Int,
    ) : ChangeApplyResultDocument

    @Serializable
    @SerialName("RECOVERY_REQUIRED")
    data class RecoveryRequired(
        @SerialName("plan_identity") val planIdentity: String,
        val changes: List<ChangeFilePreviewDocument>,
        val reason: ChangeApplyRecoveryReasonDocument,
    ) : ChangeApplyResultDocument
}

@Serializable
@JsonClassDiscriminator("state")
internal sealed interface ChangeBindingComparisonDocument {
    @Serializable @SerialName("NOT_RECORDED") data object NotRecorded : ChangeBindingComparisonDocument

    @Serializable
    @SerialName("COMPARED")
    data class Compared(val scope: ChangeBindingScopeDocument) : ChangeBindingComparisonDocument
}

@Serializable
internal enum class ChangeBindingScopeDocument {
    WORKSPACE_SOURCES
}

@Serializable
internal enum class ChangeApplyUnverifiedReasonDocument {
    VERIFICATION_UNAVAILABLE,
    ORIGINAL_OWNER_MISMATCH,
    MODEL_MOVED,
    CURRENT_STATE_UNAVAILABLE,
    SOURCE_POSTIMAGE_MISMATCH,
    COMPILER_OBSERVATION_REJECTED,
    RELATION_EVIDENCE_REJECTED,
    TRAVERSAL_EVIDENCE_REJECTED,
    DIAGNOSTIC_EVIDENCE_REJECTED,
    SEMANTIC_DELTA_REJECTED,
    RECEIPT_REJECTED,
    RECEIPT_PERSISTENCE_FAILED,
    BINDING_SCOPE_NOT_COVERED,
    EXISTING_BINDING_CAPTURED,
    BINDING_COMPARISON_UNSUPPORTED,
}

@Serializable
internal enum class ChangeApplyRecoveryReasonDocument {
    WRITE_OUTCOME_UNKNOWN,
    POST_WRITE_OBSERVATION_UNAVAILABLE,
    ATTEMPT_INTERRUPTED,
    DURABILITY_REJECTED,
}

@Serializable
internal enum class ChangeApplyQualificationDocument {
    APPLIED_UNVERIFIED,
    RECOVERY_REQUIRED,
}

@Serializable
internal enum class ChangeApplyRejectionDocument {
    PLAN_NOT_FOUND,
    ROOT_MISMATCH,
    GENERATION_STALE,
    CONTENT_CHANGED,
    WRITE_SCOPE_REJECTED,
    ROLLED_BACK,
    RECOVERY_REQUIRED,
    RESULTING_GENERATION_UNAVAILABLE,
    OBLIGATION_FAILED,
    DIAGNOSTIC_REGRESSION,
    SEMANTIC_DELTA_REJECTED,
}

@Serializable internal data class ChangeRecoverResultDocument(val state: ChangeRecoveryStateDocument)

@Serializable
internal enum class ChangeRecoveryStateDocument {
    PRIOR_STATE,
    ROLLED_BACK,
    RECOVERY_REQUIRED,
}

@Serializable
internal enum class ChangeRecoverQualificationDocument {
    MANUAL_RECOVERY_REQUIRED
}

@Serializable
internal enum class ChangeRecoverRejectionDocument {
    PLAN_NOT_FOUND,
    JOURNAL_UNAVAILABLE,
    RECOVERY_FAILED,
}

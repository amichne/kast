@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/** Closed public mutation intent; no generic edit variant exists. */
@Serializable
@JsonClassDiscriminator("kind")
sealed interface ChangeIntentDocument {
    @Serializable
    @SerialName("ADD_FILE")
    data class AddFile(
        @SerialName("relative_path") val relativePath: ProtocolText,
        val content: ProtocolText,
    ) : ChangeIntentDocument

    @Serializable
    @SerialName("ADD_DECLARATION")
    data class AddDeclaration(
        @SerialName("exact_target") val exactTarget: ProtocolText,
        val declaration: ProtocolText,
    ) : ChangeIntentDocument

    @Serializable
    @SerialName("REPLACE_BODY")
    data class ReplaceBody(
        @SerialName("exact_target") val exactTarget: ProtocolText,
        val body: ProtocolText,
    ) : ChangeIntentDocument

    @Serializable
    @SerialName("REPLACE_DECLARATION")
    data class ReplaceDeclaration(
        @SerialName("exact_target") val exactTarget: ProtocolText,
        val replacement: ProtocolText,
    ) : ChangeIntentDocument

    @Serializable
    @SerialName("RENAME_SYMBOL")
    data class RenameSymbol(
        @SerialName("exact_target") val exactTarget: ProtocolText,
        @SerialName("new_name") val newName: ProtocolText,
    ) : ChangeIntentDocument
}

@Serializable data class ChangePlanRequest(val intent: ChangeIntentDocument) : OperationRequest

/** One agent-facing change request. The host still stores and verifies an exact intermediate plan. */
@Serializable data class ChangeRequest(val intent: ChangeIntentDocument) : OperationRequest

@Serializable
data class ChangeResult(
    @SerialName("plan_identity") val planIdentity: ProtocolText,
    @SerialName("receipt_identity") val receiptIdentity: ProtocolText,
) : OperationResult

@Serializable
enum class ChangeQualification : OperationQualification {
    RECOVERY_REQUIRED
}

@Serializable
enum class ChangeRejection : OperationRejection {
    PLANNING_REJECTED,
    AUTHORIZATION_UNAVAILABLE,
    APPLY_REJECTED,
    APPLY_UNVERIFIED,
    RECOVERY_UNAVAILABLE,
}

enum class ChangeFilePreviewKind {
    ADD,
    DELETE,
    UPDATE,
}

enum class ChangePreviewPathFailure {
    BLANK,
    INVALID,
    ABSOLUTE,
    NOT_NORMALIZED,
    ESCAPES_WORKSPACE,
    CONTROL_CHARACTER,
}

@JvmInline
value class ChangePreviewPath private constructor(val value: String) {
    companion object {
        fun parse(raw: String): Refinement<ChangePreviewPath, ChangePreviewPathFailure> {
            if (raw.isBlank()) return Refinement.Rejected(ChangePreviewPathFailure.BLANK)
            if (raw.any(Char::isISOControl)) {
                return Refinement.Rejected(ChangePreviewPathFailure.CONTROL_CHARACTER)
            }
            val path =
                try {
                    Path.of(raw)
                } catch (_: InvalidPathException) {
                    return Refinement.Rejected(ChangePreviewPathFailure.INVALID)
                }
            if (path.isAbsolute) return Refinement.Rejected(ChangePreviewPathFailure.ABSOLUTE)
            if (path.any { segment -> segment.toString() == ".." }) {
                return Refinement.Rejected(ChangePreviewPathFailure.ESCAPES_WORKSPACE)
            }
            if (path.normalize().toString().replace('\\', '/') != raw) {
                return Refinement.Rejected(ChangePreviewPathFailure.NOT_NORMALIZED)
            }
            return Refinement.Refined(ChangePreviewPath(raw))
        }
    }
}

enum class ChangePreviewDiffFailure {
    BLANK,
    TOO_LARGE,
    CONTROL_CHARACTER,
}

@JvmInline
value class ChangePreviewDiff private constructor(val value: String) {
    companion object {
        private const val MAXIMUM_UTF8_BYTES = 512 * 1024

        fun parse(raw: String): Refinement<ChangePreviewDiff, ChangePreviewDiffFailure> =
            when {
                raw.isBlank() -> Refinement.Rejected(ChangePreviewDiffFailure.BLANK)
                raw.toByteArray(Charsets.UTF_8).size > MAXIMUM_UTF8_BYTES ->
                    Refinement.Rejected(ChangePreviewDiffFailure.TOO_LARGE)
                raw.any { character ->
                    character.isISOControl() && character !in setOf('\n', '\t')
                } -> Refinement.Rejected(ChangePreviewDiffFailure.CONTROL_CHARACTER)
                else -> Refinement.Refined(ChangePreviewDiff(raw))
            }
    }
}

/** One bounded, transport-safe change fragment whose path and diff retain their domain roles. */
data class ChangeFilePreview(
    val path: ChangePreviewPath,
    val kind: ChangeFilePreviewKind,
    val diff: ChangePreviewDiff,
)

enum class ChangeFilePreviewSetFailure {
    EMPTY,
    DUPLICATE_PATH,
}

/** Non-empty set of files changed by one admitted semantic plan. */
class ChangeFilePreviewSet private constructor(entries: List<ChangeFilePreview>) {
    val entries: List<ChangeFilePreview> = entries.toList()

    override fun equals(other: Any?): Boolean = other is ChangeFilePreviewSet && entries == other.entries

    override fun hashCode(): Int = entries.hashCode()

    override fun toString(): String = "ChangeFilePreviewSet(entries=$entries)"

    companion object {
        fun admit(entries: List<ChangeFilePreview>): Refinement<ChangeFilePreviewSet, ChangeFilePreviewSetFailure> =
            when {
                entries.isEmpty() -> Refinement.Rejected(ChangeFilePreviewSetFailure.EMPTY)
                entries.map { it.path }.distinct().size != entries.size ->
                    Refinement.Rejected(ChangeFilePreviewSetFailure.DUPLICATE_PATH)
                else -> Refinement.Refined(ChangeFilePreviewSet(entries))
            }
    }
}

data class ChangePlanResult(
    val planIdentity: ProtocolText,
    val changes: ChangeFilePreviewSet,
) : OperationResult

enum class ChangePlanQualification : OperationQualification {
    OPTIONAL_EVIDENCE_INCOMPLETE
}

enum class ChangePlanRejection : OperationRejection {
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
data class ChangeApplyRequest(@SerialName("plan_identity") val planIdentity: ProtocolText) : OperationRequest

/** An observed write effect never implies that verification or receipt issuance succeeded. */
sealed interface ChangeApplyResult : OperationResult {
    val changes: ChangeFilePreviewSet

    data class Verified(
        val receiptIdentity: ProtocolText,
        override val changes: ChangeFilePreviewSet,
        val bindings: ChangeBindingComparison,
    ) : ChangeApplyResult

    data class VerifiedBody(
        val receiptIdentity: ProtocolText,
        val freshReference: ProtocolText,
        override val changes: ChangeFilePreviewSet,
    ) : ChangeApplyResult

    data class AppliedUnverified(
        val planIdentity: ProtocolText,
        override val changes: ChangeFilePreviewSet,
        val reason: ChangeApplyUnverifiedReason,
    ) : ChangeApplyResult

    /** The compiler reports errors in the target file with this edit, so no receipt exists. */
    data class CompilerRejected(
        val planIdentity: ProtocolText,
        override val changes: ChangeFilePreviewSet,
        val errors: ChangeCompilerErrors,
    ) : ChangeApplyResult

    data class RecoveryRequired(
        val planIdentity: ProtocolText,
        override val changes: ChangeFilePreviewSet,
        val reason: ChangeApplyRecoveryReason,
    ) : ChangeApplyResult

    companion object {
        /**
         * Existing installed callers have already issued a verified receipt. Such a receipt predates the comparison of
         * reference targets.
         */
        operator fun invoke(receiptIdentity: ProtocolText, changes: ChangeFilePreviewSet): Verified =
            Verified(receiptIdentity, changes, ChangeBindingComparison.NotRecorded)
    }
}

/** What a verified added declaration states about the references that existed before the edit. */
sealed interface ChangeBindingComparison {
    /** The receipt predates the comparison. It states nothing about existing references. */
    data object NotRecorded : ChangeBindingComparison

    /** In [scope], no reference outside the added text resolves to a declaration that the edit introduced. */
    data class Compared(val scope: ChangeBindingScope) : ChangeBindingComparison
}

/** The source that a comparison of reference targets read completely. */
enum class ChangeBindingScope {
    /** Each production, test and generated source root of the imported project model. Libraries are outside. */
    WORKSPACE_SOURCES
}

enum class ChangeApplyUnverifiedReason {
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

    /** Kast could not read all references to the added declaration, so it cannot state that none was captured. */
    BINDING_SCOPE_NOT_COVERED,

    /** A reference that existed before the edit resolves to the added declaration. */
    EXISTING_BINDING_CAPTURED,
    BINDING_COMPARISON_UNSUPPORTED,
}

enum class ChangeApplyRecoveryReason {
    WRITE_OUTCOME_UNKNOWN,
    POST_WRITE_OBSERVATION_UNAVAILABLE,
    ATTEMPT_INTERRUPTED,
    DURABILITY_REJECTED,
}

enum class ChangeApplyQualification : OperationQualification {
    APPLIED_UNVERIFIED,
    RECOVERY_REQUIRED,
}

enum class ChangeApplyRejection : OperationRejection {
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

@Serializable
data class ChangeRecoverRequest(@SerialName("plan_identity") val planIdentity: ProtocolText) : OperationRequest

data class ChangeRecoverResult(val state: ChangeRecoveryDocumentState) : OperationResult

enum class ChangeRecoveryDocumentState {
    PRIOR_STATE,
    ROLLED_BACK,
    RECOVERY_REQUIRED,
}

enum class ChangeRecoverQualification : OperationQualification {
    MANUAL_RECOVERY_REQUIRED
}

enum class ChangeRecoverRejection : OperationRejection {
    PLAN_NOT_FOUND,
    JOURNAL_UNAVAILABLE,
    RECOVERY_FAILED,
}

@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/** What the workspace source holds after a rejected edit. */
@Serializable
enum class ChangeSourceState {
    UNCHANGED,
    RESTORED,
    UNCONFIRMED,
}

/** A finite direction for the caller. It authorizes no write, retry or recovery. */
@Serializable
enum class ChangeNextAction {
    CORRECT_EDIT,
    CHOOSE_ANOTHER_TARGET,
    FIND_TARGET_AGAIN,
    USE_ANOTHER_EDIT_TOOL,
    MAKE_SOURCE_WRITABLE,
    CHECK_WORKSPACE_STATUS,
    INSPECT_SOURCE,
    READ_PHASE_DOCUMENT,
    REPORT_FAILURE,
}

@Serializable
enum class ChangeRunPhase {
    PLANNING,
    APPLICATION,
}

/** A phase gave no document of its own contract, so the retained document is the only evidence of the cause. */
@Serializable
enum class ChangePhaseFailure {
    REPLY_MISSING,
    REPLY_UNRECOGNIZED,
}

/** Why an edit was rejected, what the source holds now, and what to do next. */
@Serializable
@JsonClassDiscriminator("stage")
sealed interface ChangeRunExplanation {
    val source: ChangeSourceState
    val message: String
    val nextAction: ChangeNextAction

    /** The edit was refused before any write. */
    @Serializable
    @SerialName("PLANNING")
    data class Planning
    private constructor(
        val reason: ChangePlanRejection,
        override val source: ChangeSourceState,
        override val message: String,
        @SerialName("next_action") override val nextAction: ChangeNextAction,
    ) : ChangeRunExplanation {
        constructor(
            reason: ChangePlanRejection
        ) : this(
            reason,
            ChangeSourceState.UNCHANGED,
            explain(reason.sentence(), ChangeSourceState.UNCHANGED),
            reason.nextAction(),
        )
    }

    /** The planned edit was refused at the write boundary. */
    @Serializable
    @SerialName("APPLICATION")
    data class Application
    private constructor(
        val reason: ChangeApplyRejection,
        override val source: ChangeSourceState,
        override val message: String,
        @SerialName("next_action") override val nextAction: ChangeNextAction,
    ) : ChangeRunExplanation {
        constructor(reason: ChangeApplyRejection) : this(reason, reason.sourceState())

        private constructor(
            reason: ChangeApplyRejection,
            source: ChangeSourceState,
        ) : this(reason, source, explain(reason.sentence(), source), source.direct(reason.nextAction()))
    }

    /** The write happened, and the compiler reports errors in the file that contains it. */
    @Serializable
    @SerialName("COMPILATION")
    data class Compilation
    private constructor(
        override val source: ChangeSourceState,
        override val message: String,
        @SerialName("next_action") override val nextAction: ChangeNextAction,
        @SerialName("compiler_errors") val compilerErrors: List<ChangeCompilerErrorDocument>,
        @SerialName("compiler_error_count") val compilerErrorCount: Int,
    ) : ChangeRunExplanation {
        constructor(
            errors: ChangeCompilerErrors,
            source: ChangeSourceState,
        ) : this(
            source,
            explain(
                "With this edit, the compiler reports ${errors.total} error(s) in the target file. " +
                    "Lines and columns refer to the file with the edit in it.",
                source,
            ),
            source.direct(ChangeNextAction.CORRECT_EDIT),
            errors.entries.map(ChangeCompilerErrorDocument::from),
            errors.total,
        )
    }

    /** The write happened, and Kast could not prove its result. */
    @Serializable
    @SerialName("VERIFICATION")
    data class Verification
    private constructor(
        val reason: ChangeApplyUnverifiedReason,
        override val source: ChangeSourceState,
        override val message: String,
        @SerialName("next_action") override val nextAction: ChangeNextAction,
    ) : ChangeRunExplanation {
        constructor(
            reason: ChangeApplyUnverifiedReason,
            source: ChangeSourceState,
        ) : this(reason, source, explain(reason.sentence(), source), source.direct(reason.nextAction()))
    }

    /** The write itself has no confirmed outcome. */
    @Serializable
    @SerialName("WRITE")
    data class Write
    private constructor(
        val reason: ChangeApplyRecoveryReason,
        override val source: ChangeSourceState,
        override val message: String,
        @SerialName("next_action") override val nextAction: ChangeNextAction,
    ) : ChangeRunExplanation {
        constructor(
            reason: ChangeApplyRecoveryReason,
            source: ChangeSourceState,
        ) : this(
            reason,
            source,
            explain(reason.sentence(), source),
            source.direct(ChangeNextAction.FIND_TARGET_AGAIN),
        )
    }

    /** A phase answered outside its contract. */
    @Serializable
    @SerialName("PHASE")
    data class Phase
    private constructor(
        val phase: ChangeRunPhase,
        val reason: ChangePhaseFailure,
        override val source: ChangeSourceState,
        override val message: String,
        @SerialName("next_action") override val nextAction: ChangeNextAction,
    ) : ChangeRunExplanation {
        constructor(
            phase: ChangeRunPhase,
            reason: ChangePhaseFailure,
            source: ChangeSourceState,
        ) : this(phase, reason, source, explain(phase.sentence(reason), source), source.direct(reason.nextAction()))

        /**
         * The Host refused to plan because [unimported] could hold source that the edit depends on. The retained
         * document has this cause, so the message states it with the command that clears it.
         */
        constructor(
            unimported: QueryUnimportedSourceRootsDocument
        ) : this(
            ChangeRunPhase.PLANNING,
            ChangePhaseFailure.REPLY_UNRECOGNIZED,
            ChangeSourceState.UNCHANGED,
            explain(unimported.sentence(), ChangeSourceState.UNCHANGED),
            ChangePhaseFailure.REPLY_UNRECOGNIZED.nextAction(),
        )
    }
}

private fun explain(reason: String, source: ChangeSourceState): String =
    when (source) {
        ChangeSourceState.UNCHANGED -> "$reason Kast did not change the source."
        ChangeSourceState.RESTORED -> "$reason The source holds its content from before the edit."
        ChangeSourceState.UNCONFIRMED ->
            "$reason Kast could not confirm that the original source is back. " +
                "Look at the file and the diff before you edit again."
    }

private const val NAMED_ROOTS = 5

/** The retained document holds each root, so a long list ends with its total here. */
private fun QueryUnimportedSourceRootsDocument.sentence(): String =
    "Kast could not plan the edit, because it did not import these source directories: " +
        roots.joinToString(
            limit = NAMED_ROOTS,
            truncated = "and ${roots.size - NAMED_ROOTS} more (${roots.size} in total)",
        ) {
            it.value
        } +
        ". Run `$recoveryCommand`, find the target again, then send the edit again."

/** An unconfirmed source outranks each other direction. */
private fun ChangeSourceState.direct(action: ChangeNextAction): ChangeNextAction =
    when (this) {
        ChangeSourceState.UNCHANGED,
        ChangeSourceState.RESTORED -> action
        ChangeSourceState.UNCONFIRMED -> ChangeNextAction.INSPECT_SOURCE
    }

private fun ChangeRunPhase.sentence(reason: ChangePhaseFailure): String {
    val (step, field) =
        when (this) {
            ChangeRunPhase.PLANNING -> "plan" to "plan"
            ChangeRunPhase.APPLICATION -> "apply" to "application"
        }
    return when (reason) {
        ChangePhaseFailure.REPLY_MISSING -> "Kast got no readable reply when it tried to $step the edit."
        ChangePhaseFailure.REPLY_UNRECOGNIZED ->
            "Kast could not $step the edit. The field error.$field holds the failure."
    }
}

private fun ChangePhaseFailure.nextAction(): ChangeNextAction =
    when (this) {
        ChangePhaseFailure.REPLY_MISSING -> ChangeNextAction.CHECK_WORKSPACE_STATUS
        ChangePhaseFailure.REPLY_UNRECOGNIZED -> ChangeNextAction.READ_PHASE_DOCUMENT
    }

private const val FIND_AGAIN = "Run kast find again and use the new reference."

@Suppress("CyclomaticComplexMethod") // One total sentence for each finite reason.
private fun ChangePlanRejection.sentence(): String =
    when (this) {
        ChangePlanRejection.UNSUPPORTED_HOSTED_INTENT -> "Kast supports only add-declaration and replace-body edits."
        ChangePlanRejection.WORKSPACE_NOT_READY -> "The workspace is not ready to plan an edit."
        ChangePlanRejection.EXACT_SYMBOL_REQUIRED ->
            "The target reference does not name a declaration in the current source. $FIND_AGAIN"
        ChangePlanRejection.EDITABLE_TARGET_REQUIRED ->
            "The target is not in one authored source root of this workspace."
        ChangePlanRejection.RELATION_READ_REQUIRED -> "Kast could not read all uses of the target."
        ChangePlanRejection.REQUIRED_TRAVERSAL_INCOMPLETE -> "Kast could not follow all uses of the target."
        ChangePlanRejection.DIAGNOSTIC_CHECK_REQUIRED -> "Kast could not check the target file for compiler errors."
        ChangePlanRejection.RECOVERY_REQUIRED -> "Kast could not store the edit plan that recovery needs."
        ChangePlanRejection.INTENT_REJECTED -> "Kast could not plan the edit from its evidence."
        ChangePlanRejection.FUNCTION_TARGET_REQUIRED -> "The target of replace-body must be a function."
        ChangePlanRejection.BLOCK_BODY_REQUIRED ->
            "The target function has an expression body (= …). replace-body replaces only a block body in braces."
        ChangePlanRejection.FUNCTION_BODY_ABSENT -> "The target function has no body."
        ChangePlanRejection.INLINE_FUNCTION_UNSUPPORTED -> "replace-body does not support inline functions."
        ChangePlanRejection.CONTRACT_FUNCTION_UNSUPPORTED ->
            "replace-body does not support a function that declares a contract."
        ChangePlanRejection.BODY_SYNTAX_REJECTED ->
            "The new body is not one complete Kotlin block. " +
                "It must start with { and end with }, have LF line endings and declare no contract."
        ChangePlanRejection.DECLARATION_SYNTAX_REJECTED ->
            "The new text is not one complete Kotlin class, object, function, property or type alias."
        ChangePlanRejection.TOP_LEVEL_TARGET_REQUIRED ->
            "The target is a member or a local declaration. add-declaration needs a top-level target. " +
                "To add a member, target its top-level class or object."
        ChangePlanRejection.CLASS_BODY_REQUIRED -> "The target class has no body in braces to hold the new declaration."
        ChangePlanRejection.KOTLIN_TARGET_REQUIRED -> "The target is not in a Kotlin file."
        ChangePlanRejection.GENERATED_TARGET -> "The target is in a generated source root."
        ChangePlanRejection.TARGET_UNAVAILABLE ->
            "The target declaration is no longer at its recorded position. $FIND_AGAIN"
        ChangePlanRejection.TARGET_READ_ONLY -> "The target file is read-only."
        ChangePlanRejection.WORKSPACE_CHANGED -> "The workspace changed while Kast planned the edit. $FIND_AGAIN"
        ChangePlanRejection.SOURCE_CHANGED -> "The target file changed while Kast planned the edit. $FIND_AGAIN"
        ChangePlanRejection.COMPILER_UNAVAILABLE -> "The compiler could not analyze the target or the new text."
    }

private fun ChangePlanRejection.nextAction(): ChangeNextAction =
    when (this) {
        ChangePlanRejection.EXACT_SYMBOL_REQUIRED,
        ChangePlanRejection.TARGET_UNAVAILABLE,
        ChangePlanRejection.WORKSPACE_CHANGED,
        ChangePlanRejection.SOURCE_CHANGED -> ChangeNextAction.FIND_TARGET_AGAIN
        ChangePlanRejection.BODY_SYNTAX_REJECTED,
        ChangePlanRejection.DECLARATION_SYNTAX_REJECTED -> ChangeNextAction.CORRECT_EDIT
        ChangePlanRejection.FUNCTION_TARGET_REQUIRED,
        ChangePlanRejection.TOP_LEVEL_TARGET_REQUIRED -> ChangeNextAction.CHOOSE_ANOTHER_TARGET
        ChangePlanRejection.UNSUPPORTED_HOSTED_INTENT,
        ChangePlanRejection.EDITABLE_TARGET_REQUIRED,
        ChangePlanRejection.RELATION_READ_REQUIRED,
        ChangePlanRejection.REQUIRED_TRAVERSAL_INCOMPLETE,
        ChangePlanRejection.DIAGNOSTIC_CHECK_REQUIRED,
        ChangePlanRejection.INTENT_REJECTED,
        ChangePlanRejection.BLOCK_BODY_REQUIRED,
        ChangePlanRejection.FUNCTION_BODY_ABSENT,
        ChangePlanRejection.INLINE_FUNCTION_UNSUPPORTED,
        ChangePlanRejection.CONTRACT_FUNCTION_UNSUPPORTED,
        ChangePlanRejection.CLASS_BODY_REQUIRED,
        ChangePlanRejection.KOTLIN_TARGET_REQUIRED,
        ChangePlanRejection.GENERATED_TARGET -> ChangeNextAction.USE_ANOTHER_EDIT_TOOL
        ChangePlanRejection.TARGET_READ_ONLY -> ChangeNextAction.MAKE_SOURCE_WRITABLE
        ChangePlanRejection.WORKSPACE_NOT_READY,
        ChangePlanRejection.COMPILER_UNAVAILABLE -> ChangeNextAction.CHECK_WORKSPACE_STATUS
        ChangePlanRejection.RECOVERY_REQUIRED -> ChangeNextAction.REPORT_FAILURE
    }

private fun ChangeApplyRejection.sentence(): String =
    when (this) {
        ChangeApplyRejection.PLAN_NOT_FOUND -> "Kast could not find the stored plan of this edit."
        ChangeApplyRejection.ROOT_MISMATCH -> "The plan belongs to another workspace."
        ChangeApplyRejection.GENERATION_STALE,
        ChangeApplyRejection.CONTENT_CHANGED ->
            "The source or the workspace changed between the plan and the write. $FIND_AGAIN"
        ChangeApplyRejection.WRITE_SCOPE_REJECTED -> "Kast could not reserve the planned write."
        ChangeApplyRejection.ROLLED_BACK -> "This plan was already rolled back."
        ChangeApplyRejection.RECOVERY_REQUIRED -> "An earlier attempt of this edit needs recovery."
        ChangeApplyRejection.RESULTING_GENERATION_UNAVAILABLE -> "The workspace gave no current state after the write."
        ChangeApplyRejection.OBLIGATION_FAILED -> "The edit did not meet a verification obligation of its plan."
        ChangeApplyRejection.DIAGNOSTIC_REGRESSION -> "The edit adds compiler errors."
        ChangeApplyRejection.SEMANTIC_DELTA_REJECTED -> "The edit changed other declarations than the plan states."
    }

/** Reasons that a producer can raise after a write never claim an unchanged source. */
private fun ChangeApplyRejection.sourceState(): ChangeSourceState =
    when (this) {
        ChangeApplyRejection.PLAN_NOT_FOUND,
        ChangeApplyRejection.ROOT_MISMATCH,
        ChangeApplyRejection.GENERATION_STALE,
        ChangeApplyRejection.CONTENT_CHANGED,
        ChangeApplyRejection.WRITE_SCOPE_REJECTED -> ChangeSourceState.UNCHANGED
        ChangeApplyRejection.ROLLED_BACK -> ChangeSourceState.RESTORED
        ChangeApplyRejection.RECOVERY_REQUIRED,
        ChangeApplyRejection.RESULTING_GENERATION_UNAVAILABLE,
        ChangeApplyRejection.OBLIGATION_FAILED,
        ChangeApplyRejection.DIAGNOSTIC_REGRESSION,
        ChangeApplyRejection.SEMANTIC_DELTA_REJECTED -> ChangeSourceState.UNCONFIRMED
    }

private fun ChangeApplyRejection.nextAction(): ChangeNextAction =
    when (this) {
        ChangeApplyRejection.PLAN_NOT_FOUND,
        ChangeApplyRejection.ROOT_MISMATCH,
        ChangeApplyRejection.WRITE_SCOPE_REJECTED -> ChangeNextAction.REPORT_FAILURE
        ChangeApplyRejection.GENERATION_STALE,
        ChangeApplyRejection.CONTENT_CHANGED,
        ChangeApplyRejection.ROLLED_BACK -> ChangeNextAction.FIND_TARGET_AGAIN
        ChangeApplyRejection.RECOVERY_REQUIRED,
        ChangeApplyRejection.RESULTING_GENERATION_UNAVAILABLE -> ChangeNextAction.INSPECT_SOURCE
        ChangeApplyRejection.OBLIGATION_FAILED,
        ChangeApplyRejection.DIAGNOSTIC_REGRESSION,
        ChangeApplyRejection.SEMANTIC_DELTA_REJECTED -> ChangeNextAction.CORRECT_EDIT
    }

private fun ChangeApplyUnverifiedReason.sentence(): String =
    when (this) {
        ChangeApplyUnverifiedReason.VERIFICATION_UNAVAILABLE -> "The workspace was not ready to verify the edit."
        ChangeApplyUnverifiedReason.ORIGINAL_OWNER_MISMATCH -> "The workspace Host restarted during the edit."
        ChangeApplyUnverifiedReason.MODEL_MOVED -> "The Gradle project model changed during the edit."
        ChangeApplyUnverifiedReason.CURRENT_STATE_UNAVAILABLE -> "The workspace changed while Kast verified the edit."
        ChangeApplyUnverifiedReason.SOURCE_POSTIMAGE_MISMATCH ->
            "The target file did not hold the planned text after the write."
        ChangeApplyUnverifiedReason.COMPILER_OBSERVATION_REJECTED ->
            "The compiler did not confirm the edited declaration and its unchanged signature. " +
                "An added declaration can have the name and kind of one that is already in the file."
        ChangeApplyUnverifiedReason.RELATION_EVIDENCE_REJECTED,
        ChangeApplyUnverifiedReason.TRAVERSAL_EVIDENCE_REJECTED ->
            "Kast could not read all uses of the target after the edit."
        ChangeApplyUnverifiedReason.DIAGNOSTIC_EVIDENCE_REJECTED ->
            "Kast could not check the edited file for compiler errors."
        ChangeApplyUnverifiedReason.SEMANTIC_DELTA_REJECTED ->
            "The edit changed other declarations than the plan states."
        ChangeApplyUnverifiedReason.RECEIPT_REJECTED -> "The verified edit did not match its receipt."
        ChangeApplyUnverifiedReason.RECEIPT_PERSISTENCE_FAILED -> "Kast could not store the receipt of the edit."
        ChangeApplyUnverifiedReason.BINDING_SCOPE_NOT_COVERED ->
            "Kast could not read all references to the added declaration in the workspace sources. " +
                "Thus it cannot state that each existing reference keeps its target."
        ChangeApplyUnverifiedReason.EXISTING_BINDING_CAPTURED ->
            "A reference that was in the source before the edit resolves to the added declaration. " +
                "The edit changes what existing code calls or reads."
        ChangeApplyUnverifiedReason.BINDING_COMPARISON_UNSUPPORTED ->
            "Kast cannot verify an added companion object or an added type alias that is not of a function type. " +
                "Such a declaration can change what existing code calls, and Kast cannot list each of those calls."
    }

private fun ChangeApplyUnverifiedReason.nextAction(): ChangeNextAction =
    when (this) {
        ChangeApplyUnverifiedReason.VERIFICATION_UNAVAILABLE,
        ChangeApplyUnverifiedReason.RELATION_EVIDENCE_REJECTED,
        ChangeApplyUnverifiedReason.TRAVERSAL_EVIDENCE_REJECTED,
        ChangeApplyUnverifiedReason.DIAGNOSTIC_EVIDENCE_REJECTED,
        ChangeApplyUnverifiedReason.BINDING_SCOPE_NOT_COVERED -> ChangeNextAction.CHECK_WORKSPACE_STATUS
        ChangeApplyUnverifiedReason.ORIGINAL_OWNER_MISMATCH,
        ChangeApplyUnverifiedReason.MODEL_MOVED,
        ChangeApplyUnverifiedReason.CURRENT_STATE_UNAVAILABLE,
        ChangeApplyUnverifiedReason.SOURCE_POSTIMAGE_MISMATCH -> ChangeNextAction.FIND_TARGET_AGAIN
        ChangeApplyUnverifiedReason.COMPILER_OBSERVATION_REJECTED,
        ChangeApplyUnverifiedReason.SEMANTIC_DELTA_REJECTED,
        ChangeApplyUnverifiedReason.EXISTING_BINDING_CAPTURED -> ChangeNextAction.CORRECT_EDIT
        ChangeApplyUnverifiedReason.RECEIPT_REJECTED,
        ChangeApplyUnverifiedReason.RECEIPT_PERSISTENCE_FAILED -> ChangeNextAction.REPORT_FAILURE
        ChangeApplyUnverifiedReason.BINDING_COMPARISON_UNSUPPORTED -> ChangeNextAction.USE_ANOTHER_EDIT_TOOL
    }

private fun ChangeApplyRecoveryReason.sentence(): String =
    when (this) {
        ChangeApplyRecoveryReason.WRITE_OUTCOME_UNKNOWN -> "Kast could not confirm the outcome of the write."
        ChangeApplyRecoveryReason.POST_WRITE_OBSERVATION_UNAVAILABLE ->
            "Kast could not read the target file after the write."
        ChangeApplyRecoveryReason.ATTEMPT_INTERRUPTED -> "The write stopped before it was complete."
        ChangeApplyRecoveryReason.DURABILITY_REJECTED -> "Kast could not record the write for recovery."
    }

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
    RESTORE_EARLIER_EDIT,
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

    /**
     * The Host refused a phase, because a Gradle file changed after the import that issued the target. It compares the
     * files before it starts the phase, so the source is always unchanged.
     */
    @Serializable
    @SerialName("MODEL_REFRESH")
    data class ModelRefresh
    private constructor(
        val phase: ChangeRunPhase,
        override val source: ChangeSourceState,
        override val message: String,
        @SerialName("next_action") override val nextAction: ChangeNextAction,
    ) : ChangeRunExplanation {
        constructor(
            phase: ChangeRunPhase
        ) : this(
            phase,
            ChangeSourceState.UNCHANGED,
            explain(
                "A Gradle file changed after Kast imported the project, so the target reference is out of date. " +
                    FIND_AGAIN,
                ChangeSourceState.UNCHANGED,
            ),
            ChangeNextAction.FIND_TARGET_AGAIN,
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
                "Look at the file and the diff, then run `$EDIT_RESTORE_COMMAND` before you edit again."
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

internal const val FIND_AGAIN = "Run kast find again and use the new reference."

private fun ChangeApplyRejection.sentence(): String =
    when (this) {
        ChangeApplyRejection.PLAN_NOT_FOUND -> "Kast could not find the stored plan of this edit."
        ChangeApplyRejection.ROOT_MISMATCH -> "The plan belongs to another workspace."
        ChangeApplyRejection.GENERATION_STALE,
        ChangeApplyRejection.CONTENT_CHANGED ->
            "The source or the workspace changed between the plan and the write. $FIND_AGAIN"
        ChangeApplyRejection.WRITE_SCOPE_REJECTED -> "Kast could not reserve the planned write."
        ChangeApplyRejection.EARLIER_EDIT_UNFINISHED ->
            "An earlier edit in this workspace did not finish, so Kast wrote nothing. " +
                "Run $EDIT_RESTORE_COMMAND, then find the target again and send the edit again."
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
        ChangeApplyRejection.WRITE_SCOPE_REJECTED,
        ChangeApplyRejection.EARLIER_EDIT_UNFINISHED -> ChangeSourceState.UNCHANGED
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
        ChangeApplyRejection.EARLIER_EDIT_UNFINISHED -> ChangeNextAction.RESTORE_EARLIER_EDIT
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
            "The compiler did not confirm the edited declaration and its unchanged signature."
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

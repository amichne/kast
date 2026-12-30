package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.CapabilityMarker
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonClassDiscriminator

/**
 * The source to inspect and the inspections to run. [path] names one Kotlin file or one directory. [profile] is the XML
 * text of an IntelliJ inspection profile, so the caller, and never the IDE, decides which inspections apply.
 */
@Serializable data class InspectionSelectionDocument(val path: ProtocolText, val profile: ProtocolText)

/** `inspection.run` reports what an IntelliJ inspection profile finds. It writes no file. */
@Serializable data class InspectionRunRequest(val selection: InspectionSelectionDocument) : OperationRequest

/**
 * The findings of one profile and each part of the selection that no inspection covered.
 *
 * Without a gap, [findings] is every finding of the profile in the selected files. With a gap it is a known minimum,
 * and an empty list then proves nothing.
 */
@Serializable
data class InspectionRunResult(
    val profile: ProtocolText,
    @SerialName("inspected_files") @ProtocolIntegerConstraint(minimum = 0) val inspectedFiles: Int,
    /** The enabled inspections that ran on Kotlin source. */
    @SerialName("inspections_run") @ProtocolIntegerConstraint(minimum = 0) val inspectionsRun: Int,
    val findings: BoundedProtocolList<InspectionFindingDocument>,
    val gaps: InspectionGapsDocument,
    /**
     * The enabled inspections that check modules, libraries or directories. None of them can have a finding in a Kotlin
     * file, so the answer is complete without them. The IDE runs them on the whole project.
     */
    @SerialName("inspections_outside_files") val inspectionsOutsideFiles: BoundedProtocolList<ProtocolText>,
) : OperationResult

/** One problem that an inspection reports, and whether a cleanup can end it. */
@Serializable data class InspectionFindingDocument(val problem: InspectionProblemDocument, val cleanup: CleanupDocument)

/** [rule] is the identity that a profile uses for the inspection. [severity] is the level that the profile gives it. */
@Serializable
data class InspectionProblemDocument(
    val rule: ProtocolText,
    val name: ProtocolText,
    val severity: ProtocolText,
    val message: ProtocolText,
    val site: InspectionSiteDocument,
)

/** [line] starts at one. The offsets count characters from the start of the file, and each line end counts as one. */
@Serializable
data class InspectionSiteDocument(
    @Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText,
    @ProtocolIntegerConstraint(minimum = 1) val line: Int,
    val start: ProtocolOffset,
    val end: ProtocolOffset,
)

/** What a cleanup does with one finding. Only [AVAILABLE] findings change source. */
@Serializable
enum class CleanupDocument {
    /** IntelliJ marks the inspection for Code Cleanup, and Kast can compute the edit of this finding. */
    AVAILABLE,
    /** IntelliJ does not mark the inspection for Code Cleanup. A person decides. */
    NOT_A_CLEANUP_INSPECTION,
    /** The inspection offers no edit for this finding. */
    NO_EDIT,
    /** The edit needs an answer from a person, such as one of two forms. */
    NEEDS_CHOICE,
    /** The edit also changes, creates or moves another file. */
    CHANGES_OTHER_FILES,
    /** IntelliJ gives no result for the edit before it writes. */
    NOT_COMPUTABLE,
    /** Another edit of the same cleanup changes the same text. Run the cleanup again. */
    OVERLAPS_ANOTHER_EDIT,
    /** With the edits of this inspection the file does not compile, so Kast keeps them out. */
    NEW_COMPILER_ERROR,
    /** A gap of the file keeps every edit out of it. */
    FILE_NOT_CLEANED,
}

/** What the inspection did not cover. An answer with an entry here is partial. */
@Serializable
data class InspectionGapsDocument(
    val inspections: BoundedProtocolList<SkippedInspectionDocument>,
    val files: BoundedProtocolList<InspectionFileGapDocument>,
    /** Files with a gap that [files] has no place for. */
    @SerialName("more_files") @ProtocolIntegerConstraint(minimum = 0) val moreFiles: Int,
    @SerialName("unimported_source_roots") val unimportedSourceRoots: BoundedProtocolList<ProtocolText>,
) {
    fun isEmpty(): Boolean =
        inspections.values.isEmpty() &&
            files.values.isEmpty() &&
            moreFiles == 0 &&
            unimportedSourceRoots.values.isEmpty()
}

/** The next step for a gap. It names what to change before the same command can give a complete answer. */
@Serializable
enum class InspectionNextAction {
    /** Turn the inspection off in a profile for Kast, and run it in the IDE when the team needs it. */
    DISABLE_INSPECTION,
    /** Add the named scope of the profile to the workspace, or remove it from the profile. */
    DEFINE_SCOPE,
    /** Run `kast check` on the file and correct its errors. */
    FIX_COMPILER_ERRORS,
    /** Give the module of the file a JDK that exists on this computer. */
    CONFIGURE_MODULE_JDK,
    /** Run `kast status`, and correct the state that it names. */
    CHECK_WORKSPACE_STATUS,
    /** Save the file as UTF-8. */
    SAVE_AS_UTF_8,
    /** Give the file one kind of line end. */
    NORMALIZE_LINE_ENDS,
    /** Let this user write the file. */
    MAKE_SOURCE_WRITABLE,
    /** Run the command on parts of the path. */
    SELECT_SMALLER_PATH,
    /** Run the same command again. */
    RUN_AGAIN,
    /** The inspection has a defect. Report it, and turn the inspection off until it is corrected. */
    REPORT_FAILURE,
}

/** One enabled inspection without a complete answer. The reason alone decides [nextAction]. */
@Serializable
data class SkippedInspectionDocument
private constructor(
    val rule: ProtocolText,
    val reason: SkippedInspectionReason,
    @SerialName("next_action") val nextAction: InspectionNextAction,
) {
    constructor(rule: ProtocolText, reason: SkippedInspectionReason) : this(rule, reason, reason.nextAction())
}

/** Why an inspection that the profile enables gave no complete answer. */
@Serializable
enum class SkippedInspectionReason {
    /** This Kast installation does not contain the inspection. It can belong to another language or plugin. */
    UNAVAILABLE,
    /** The inspection reads the whole project at once, and Kast does not know how it reports its problems. */
    NEEDS_WHOLE_PROJECT,
    /** IntelliJ runs the inspection only in an open editor. */
    EDITOR_ONLY,
    /** The profile has a named scope for the inspection that this workspace does not define. */
    SCOPE_UNDEFINED,
    /** The inspection stopped with a failure in at least one file. */
    FAILED,
}

private fun SkippedInspectionReason.nextAction(): InspectionNextAction =
    when (this) {
        SkippedInspectionReason.UNAVAILABLE,
        SkippedInspectionReason.NEEDS_WHOLE_PROJECT,
        SkippedInspectionReason.EDITOR_ONLY -> InspectionNextAction.DISABLE_INSPECTION
        SkippedInspectionReason.SCOPE_UNDEFINED -> InspectionNextAction.DEFINE_SCOPE
        SkippedInspectionReason.FAILED -> InspectionNextAction.REPORT_FAILURE
    }

/** One gap of one file. The reason alone decides [nextAction]. */
@Serializable
data class InspectionFileGapDocument
private constructor(
    @Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText,
    val reason: InspectionFileGapReason,
    @SerialName("next_action") val nextAction: InspectionNextAction,
) {
    constructor(file: ProtocolText, reason: InspectionFileGapReason) : this(file, reason, reason.nextAction())
}

@Serializable
enum class InspectionFileGapReason {
    /** The file has compiler errors, which can hide findings. Kast inspects it and does not clean it. */
    COMPILER_ERRORS,
    /** The module of the file has no usable JDK, so its types are unknown. */
    MODULE_JDK_UNAVAILABLE,
    /** The IDE has no Kotlin source for the file. */
    SOURCE_UNAVAILABLE,
    /** The IDE does not hold the text that the file has now. */
    SOURCE_DIFFERS_FROM_DISK,
    /** The file is no UTF-8 text. */
    NOT_UTF_8,
    /** An inspection of the file stopped with a failure, so its findings are missing. */
    INSPECTION_FAILED,
    /** The answer is full, so findings of the file are missing. Select a smaller path. */
    ANSWER_FULL,
    /** The file has more than one kind of line end, which an edit of the IDE does not keep. Kast does not clean it. */
    MIXED_LINE_ENDS,
    /** Kast may not write the file, so it does not clean it. */
    READ_ONLY,
    /** The write of the file failed. The file has its earlier content. */
    WRITE_FAILED,
}

private fun InspectionFileGapReason.nextAction(): InspectionNextAction =
    when (this) {
        InspectionFileGapReason.COMPILER_ERRORS -> InspectionNextAction.FIX_COMPILER_ERRORS
        InspectionFileGapReason.MODULE_JDK_UNAVAILABLE -> InspectionNextAction.CONFIGURE_MODULE_JDK
        InspectionFileGapReason.SOURCE_UNAVAILABLE -> InspectionNextAction.CHECK_WORKSPACE_STATUS
        InspectionFileGapReason.SOURCE_DIFFERS_FROM_DISK,
        InspectionFileGapReason.WRITE_FAILED -> InspectionNextAction.RUN_AGAIN
        InspectionFileGapReason.NOT_UTF_8 -> InspectionNextAction.SAVE_AS_UTF_8
        InspectionFileGapReason.INSPECTION_FAILED -> InspectionNextAction.REPORT_FAILURE
        InspectionFileGapReason.ANSWER_FULL -> InspectionNextAction.SELECT_SMALLER_PATH
        InspectionFileGapReason.MIXED_LINE_ENDS -> InspectionNextAction.NORMALIZE_LINE_ENDS
        InspectionFileGapReason.READ_ONLY -> InspectionNextAction.MAKE_SOURCE_WRITABLE
    }

/** The result has a gap. [InspectionGapsDocument] names each one. */
@Serializable
enum class InspectionRunQualification : OperationQualification {
    INSPECTION_INCOMPLETE
}

/** The remaining findings have a gap. An edit that the cleanup made stays in its file. */
@Serializable
enum class ChangeCleanupQualification : OperationQualification {
    INSPECTION_INCOMPLETE
}

/** Why no inspection ran. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("type")
sealed interface InspectionRunRejection : OperationRejection {
    @Serializable
    @SerialName("PROFILE")
    data class Profile(val problem: InspectionProfileProblem) : InspectionRunRejection

    @Serializable @SerialName("SCOPE") data class Scope(val problem: InspectionScopeProblem) : InspectionRunRejection

    @Serializable @SerialName("READ") data class Read(val reason: InspectionReadFailure) : InspectionRunRejection
}

@Serializable
enum class InspectionProfileProblem {
    /** The text is no well-formed XML. */
    MALFORMED_XML,
    /** The XML has no `profile` element, or IntelliJ cannot read the element. */
    NOT_A_PROFILE,
    /** The profile enables no inspection of Kotlin source, so an answer without findings would mean nothing. */
    NOTHING_ENABLED,
}

@Serializable
enum class InspectionScopeProblem {
    /** The path is not a normalized path inside the workspace. */
    INVALID,
    /** Nothing exists at the path. */
    ABSENT,
    /** The path holds no authored Kotlin source file of the project. */
    NO_KOTLIN_SOURCE,
}

@Serializable
enum class InspectionReadFailure {
    /** The IDE still reads the files of the workspace. */
    WORKSPACE_NOT_READY,
    /** The IDE could not list the source files. */
    SCOPE_UNAVAILABLE,
    /** Source changed during the inspection, so the findings can belong to an earlier text. */
    WORKSPACE_CHANGED,
}

/** `change.cleanup` makes the edits of the enabled inspections that IntelliJ marks for Code Cleanup. */
@Serializable data class ChangeCleanupRequest(val selection: InspectionSelectionDocument) : OperationRequest

/**
 * What the cleanup changed, and what it left. [applied] names each finding whose edit is in a file now, at its place
 * before the change. [remaining] has the findings that no edit ended.
 */
@Serializable
data class ChangeCleanupResult(
    @SerialName("changed_files")
    val changedFiles: BoundedProtocolList<@Serializable(with = WorkspaceFileTextSerializer::class) ProtocolText>,
    val applied: BoundedProtocolList<InspectionProblemDocument>,
    val remaining: InspectionRunResult,
) : OperationResult {
    init {
        require(changedFiles.values.toSet() == applied.values.map { it.site.file }.toSet())
    }
}

/** Why the cleanup wrote nothing. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
@JsonClassDiscriminator("type")
sealed interface ChangeCleanupRejection : OperationRejection {
    /** No inspection ran. */
    @Serializable
    @SerialName("INSPECTION")
    data class Inspection(val cause: InspectionRunRejection) : ChangeCleanupRejection

    /** An earlier `kast edit` did not end. Its restore could hide the cleanup. */
    @Serializable @SerialName("EARLIER_EDIT_UNFINISHED") data object EarlierEditUnfinished : ChangeCleanupRejection

    /** The records of earlier edits are unreadable, so Kast cannot say whether one is unfinished. */
    @Serializable @SerialName("EDIT_RECORDS_UNAVAILABLE") data object EditRecordsUnavailable : ChangeCleanupRejection

    /** Source changed after the inspection. Kast kept the newer text and wrote no file. */
    @Serializable @SerialName("SOURCE_CHANGED") data object SourceChanged : ChangeCleanupRejection
}

interface InspectionRunCapability : CapabilityMarker

interface ChangeCleanupCapability : CapabilityMarker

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

@Serializable data class SkippedInspectionDocument(val rule: ProtocolText, val reason: SkippedInspectionReason)

/** Why an inspection that the profile enables gave no complete answer. */
@Serializable
enum class SkippedInspectionReason {
    /** This Kast installation does not contain the inspection. It can belong to another language or plugin. */
    UNAVAILABLE,
    /** The inspection reads the whole project at once, and Kast runs only inspections of single files. */
    NEEDS_WHOLE_PROJECT,
    /** IntelliJ runs the inspection only in an open editor. */
    EDITOR_ONLY,
    /** The profile has a named scope for the inspection that this workspace does not define. */
    SCOPE_UNDEFINED,
    /** The inspection stopped with a failure in at least one file. */
    FAILED,
}

@Serializable
data class InspectionFileGapDocument(
    @Serializable(with = WorkspaceFileTextSerializer::class) val file: ProtocolText,
    val reason: InspectionFileGapReason,
)

@Serializable
enum class InspectionFileGapReason {
    /** The file has compiler errors, which can hide findings. Kast inspects it and does not clean it. */
    COMPILER_ERRORS,
    /** The module of the file has no usable JDK, so its types are unknown. */
    MODULE_JDK_UNAVAILABLE,
    /** The IDE has no Kotlin source for the file. */
    SOURCE_UNAVAILABLE,
    /** The IDE and the file do not hold the same UTF-8 text. */
    SOURCE_DIFFERS_FROM_DISK,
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

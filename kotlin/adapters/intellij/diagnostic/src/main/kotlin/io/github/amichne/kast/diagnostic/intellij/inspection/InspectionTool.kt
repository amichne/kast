package io.github.amichne.kast.diagnostic.intellij.inspection

import com.intellij.codeInspection.RedundantSuppressInspectionBase
import com.intellij.codeInspection.ex.ExternalAnnotatorBatchInspection
import com.intellij.codeInspection.ex.GlobalInspectionToolWrapper
import com.intellij.codeInspection.ex.InspectionToolWrapper
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import io.github.amichne.kast.protocol.contract.SkippedInspectionReason

/** How IntelliJ runs an inspection that can report a problem in a Kotlin file. */
internal sealed interface InspectionTool {
    val wrapper: InspectionToolWrapper<*, *>

    /** It visits the syntax tree of one file, together with the other inspections of this kind. */
    class SyntaxTree(override val wrapper: LocalInspectionToolWrapper) : InspectionTool

    /** IntelliJ files it under the whole project, and it still reads one file at a time. */
    class WholeFile(override val wrapper: GlobalInspectionToolWrapper) : InspectionTool

    /** It compares each `@Suppress` with what the other inspections report. */
    class Suppressions(
        override val wrapper: GlobalInspectionToolWrapper,
        val inspection: RedundantSuppressInspectionBase,
    ) : InspectionTool

    /** An editor shows its problems through an annotator, which the platform also lets run without an editor. */
    class ExternalAnnotator(override val wrapper: LocalInspectionToolWrapper) : InspectionTool

    /** It follows calls through the whole project. A file without [requiredText] can have no problem. */
    class WholeProject(override val wrapper: GlobalInspectionToolWrapper, val requiredText: String) : InspectionTool
}

internal sealed interface InspectionToolSupport {
    class Supported(val tool: InspectionTool) : InspectionToolSupport

    /** It checks modules, libraries or directories, so it can have no problem in a Kotlin file. */
    data object OutsideFiles : InspectionToolSupport

    class Unsupported(val reason: SkippedInspectionReason) : InspectionToolSupport
}

/**
 * The inspections of the platform and of the Kotlin plugin that IntelliJ runs on a whole project. Their classes do not
 * say what they report, so each one has its entry here. An inspection without an entry stays a gap of the answer.
 */
private enum class ProjectInspection(val rule: String) {
    SYNTAX_AND_ANNOTATORS("Annotator"),
    REDUNDANT_SUPPRESSION("RedundantSuppression"),
    RUN_BLOCKING("RunBlocking"),
    MODULE_DEPENDENCIES("UnnecessaryModuleDependencyInspection"),
    LIBRARIES("UnusedLibrary"),
    LANGUAGE_LEVELS("InconsistentLanguageLevel"),
    DIRECTORIES("EmptyDirectory"),
}

internal fun InspectionToolWrapper<*, *>.support(): InspectionToolSupport =
    when (this) {
        is LocalInspectionToolWrapper -> localSupport(this)
        is GlobalInspectionToolWrapper ->
            when (val shared = sharedLocalInspectionToolWrapper) {
                null -> globalSupport(this)
                else -> localSupport(shared)
            }
        // The platform class is open. A kind that Kast does not know has no part that Kast can run on one file.
        else -> InspectionToolSupport.Unsupported(SkippedInspectionReason.NEEDS_WHOLE_PROJECT)
    }

private fun localSupport(wrapper: LocalInspectionToolWrapper): InspectionToolSupport =
    when {
        !wrapper.isUnfair -> InspectionToolSupport.Supported(InspectionTool.SyntaxTree(wrapper))
        wrapper.tool is ExternalAnnotatorBatchInspection ->
            InspectionToolSupport.Supported(InspectionTool.ExternalAnnotator(wrapper))
        else -> InspectionToolSupport.Unsupported(SkippedInspectionReason.EDITOR_ONLY)
    }

private fun globalSupport(wrapper: GlobalInspectionToolWrapper): InspectionToolSupport =
    when (ProjectInspection.entries.firstOrNull { it.rule == wrapper.shortName }) {
        null -> InspectionToolSupport.Unsupported(SkippedInspectionReason.NEEDS_WHOLE_PROJECT)
        ProjectInspection.SYNTAX_AND_ANNOTATORS -> InspectionToolSupport.Supported(InspectionTool.WholeFile(wrapper))
        ProjectInspection.REDUNDANT_SUPPRESSION ->
            when (val inspection = wrapper.tool) {
                is RedundantSuppressInspectionBase ->
                    InspectionToolSupport.Supported(InspectionTool.Suppressions(wrapper, inspection))
                else -> InspectionToolSupport.Unsupported(SkippedInspectionReason.NEEDS_WHOLE_PROJECT)
            }
        ProjectInspection.RUN_BLOCKING ->
            InspectionToolSupport.Supported(InspectionTool.WholeProject(wrapper, "runBlocking"))
        ProjectInspection.MODULE_DEPENDENCIES,
        ProjectInspection.LIBRARIES,
        ProjectInspection.LANGUAGE_LEVELS,
        ProjectInspection.DIRECTORIES -> InspectionToolSupport.OutsideFiles
    }

package io.github.amichne.kast.diagnostic.intellij.inspection

import com.intellij.analysis.AnalysisScope
import com.intellij.codeInsight.daemon.impl.AnnotationHolderImpl
import com.intellij.codeInsight.daemon.impl.AnnotationSessionImpl
import com.intellij.codeInspection.CommonProblemDescriptor
import com.intellij.codeInspection.GlobalInspectionTool
import com.intellij.codeInspection.InspectionEngine
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.ProblemDescriptionsProcessor
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.ex.GlobalInspectionContextBase
import com.intellij.codeInspection.reference.RefEntity
import com.intellij.lang.ExternalLanguageAnnotators
import com.intellij.lang.annotation.Annotation
import com.intellij.lang.annotation.ExternalAnnotator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import org.jetbrains.kotlin.psi.KtFile

internal fun InspectionProfileSelection.wholeFile(
    tool: InspectionTool.WholeFile,
    file: KtFile,
): List<ProblemDescriptor> =
    withContext(file.project, AnalysisScope(file)) { context ->
        InspectionEngine.runInspectionOnFile(file, tool.wrapper, context).withoutSuppressed(tool)
    }

/**
 * The IDE has an entry point for this, which leaves out a problem that the profile of the IDE shows only as
 * information. The profile of the request decides here, so Kast reads the annotations itself.
 */
internal fun annotated(tool: InspectionTool.ExternalAnnotator, file: KtFile): List<ProblemDescriptor> =
    ExternalLanguageAnnotators.allForFile(file.language, file)
        .filter { it.pairedBatchInspectionShortName == tool.wrapper.shortName }
        .flatMap { annotations(it, file) }
        .map { problem(it, file) }
        .withoutSuppressed(tool)

private fun <Source : Any, Result : Any> annotations(
    annotator: ExternalAnnotator<Source, Result>,
    file: KtFile,
): List<Annotation> =
    annotator
        .collectInformation(file)
        ?.let(annotator::doAnnotate)
        ?.let { result ->
            AnnotationSessionImpl.computeWithSession(file, true, annotator) { holder ->
                when (holder) {
                    is AnnotationHolderImpl -> {
                        holder.applyExternalAnnotatorWithContext(file, result)
                        holder.assertAllAnnotationsCreated()
                        holder.toList()
                    }
                    else -> error("The IDE gives no list of the annotations")
                }
            }
        }
        .orEmpty()

private fun problem(annotation: Annotation, file: KtFile): ProblemDescriptor {
    val range = TextRange(annotation.startOffset, annotation.endOffset)
    val element =
        generateSequence(file.findElementAt(range.startOffset)) { it.parent }.firstOrNull { range in it.textRange }
            ?: file
    return InspectionManager.getInstance(file.project)
        .createProblemDescriptor(
            element,
            range.shiftLeft(element.textRange.startOffset),
            annotation.message.orEmpty(),
            ProblemHighlightType.GENERIC_ERROR_OR_WARNING,
            false,
        )
}

internal fun InspectionProfileSelection.wholeProject(
    tool: InspectionTool.WholeProject,
    project: Project,
): List<ProblemDescriptor> {
    val scope = AnalysisScope(project)
    val found = mutableListOf<ProblemDescriptor>()
    val processor =
        object : ProblemDescriptionsProcessor {
            override fun addProblemElement(entity: RefEntity?, vararg problems: CommonProblemDescriptor) {
                found += problems.filterIsInstance<ProblemDescriptor>()
            }
        }
    withContext(project, scope) { context ->
        val inspection: GlobalInspectionTool = tool.wrapper.tool
        inspection.runInspection(scope, InspectionManager.getInstance(project), context, processor)
    }
    return found
}

/** These entry points leave the suppression to their caller, which is the window of the IDE. */
private fun List<ProblemDescriptor>.withoutSuppressed(tool: InspectionTool): List<ProblemDescriptor> =
    filterNot { problem ->
        problem.psiElement?.let(tool.wrapper.tool::isSuppressedFor) ?: false
    }

/** The context gives an inspection the profile of the request in place of the profile of the IDE. */
private fun <Result> InspectionProfileSelection.withContext(
    project: Project,
    scope: AnalysisScope,
    run: (GlobalInspectionContextBase) -> Result,
): Result {
    val context =
        when (val created = InspectionManager.getInstance(project).createNewGlobalContext()) {
            is GlobalInspectionContextBase -> created
            else -> error("The IDE gives no context for an inspection of the project")
        }
    context.setExternalProfile(native)
    context.setCurrentScope(scope)
    return try {
        run(context)
    } finally {
        context.close(true)
    }
}

package io.github.amichne.kast.diagnostic.intellij.inspection

import com.intellij.codeInsight.daemon.impl.DaemonProgressIndicator
import com.intellij.codeInspection.InspectionEngine
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ex.InspectionToolWrapper
import com.intellij.concurrency.currentThreadContext
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.jobToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiFile
import com.intellij.util.PairProcessor
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.job
import org.jetbrains.kotlin.psi.KtFile

/** What the inspections of one file reported, and which of them stopped with a failure. */
internal class InspectionRun(val problems: List<NativeProblem>, val failed: Set<String>) {
    companion object {
        fun of(file: KtFile, profile: InspectionProfileSelection, project: ProjectInspectionRun): InspectionRun {
            val selected = profile.forFile(file)
            val onTree = selected.mapNotNull { inspection ->
                when (val tool = inspection.tool) {
                    is InspectionTool.SyntaxTree -> TreeInspection(inspection, tool)
                    is InspectionTool.WholeFile,
                    is InspectionTool.Suppressions,
                    is InspectionTool.ExternalAnnotator,
                    is InspectionTool.WholeProject -> null
                }
            }
            val alone = selected.mapNotNull { inspection ->
                when (val tool = inspection.tool) {
                    is InspectionTool.SyntaxTree -> null
                    is InspectionTool.WholeFile -> inspection to attempt { profile.wholeFile(tool, file) }
                    is InspectionTool.ExternalAnnotator -> inspection to attempt { annotated(tool, file) }
                    is InspectionTool.Suppressions ->
                        inspection to attempt { profile.redundantSuppressions(tool, file) }
                    is InspectionTool.WholeProject -> inspection to project.of(tool, file)
                }
            }
            val runs = visit(file, onTree) + alone.map { (inspection, attempt) -> attempt.run(inspection) }
            return InspectionRun(runs.flatMap { it.problems }.sorted(), runs.flatMap { it.failed }.toSet())
        }

        /** One failure ends the whole pass. Each inspection then runs alone, to keep the findings of the others. */
        private fun visit(file: KtFile, selected: List<TreeInspection>): List<InspectionRun> =
            when (val together = attempt { visitTree(file, selected) }) {
                is InspectionAttempt.Finished -> listOf(InspectionRun(together.result, emptySet()))
                InspectionAttempt.Failed ->
                    selected.map { inspection ->
                        when (val alone = attempt { visitTree(file, listOf(inspection)) }) {
                            is InspectionAttempt.Finished -> InspectionRun(alone.result, emptySet())
                            InspectionAttempt.Failed -> InspectionRun(emptyList(), setOf(inspection.selected.rule))
                        }
                    }
            }

        private fun visitTree(file: KtFile, selected: List<TreeInspection>): List<NativeProblem> {
            val range = TextRange(0, file.textLength)
            val byTool = selected.associateBy { it.tool.wrapper }
            return InspectionEngine.inspectEx(
                    selected.map { it.tool.wrapper },
                    file,
                    range,
                    range,
                    false,
                    false,
                    true,
                    PairProcessor.alwaysTrue(),
                )
                .flatMap { (tool, problems) -> problems.map { NativeProblem(byTool.getValue(tool).selected, it) } }
        }

        private fun InspectionAttempt<List<ProblemDescriptor>>.run(inspection: SelectedInspection): InspectionRun =
            when (this) {
                is InspectionAttempt.Finished -> InspectionRun(result.map { NativeProblem(inspection, it) }, emptySet())
                InspectionAttempt.Failed -> InspectionRun(emptyList(), setOf(inspection.rule))
            }

        /** IntelliJ runs inspections in parallel, so their order is not stable. */
        private fun List<NativeProblem>.sorted(): List<NativeProblem> =
            sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }, { it.rule }))
    }
}

private class TreeInspection(val selected: SelectedInspection, val tool: InspectionTool.SyntaxTree)

/** The result of each inspection that reads the whole project. Such an inspection runs once for all selected files. */
internal class ProjectInspectionRun
private constructor(
    private val attempts: Map<InspectionToolWrapper<*, *>, InspectionAttempt<List<ProblemDescriptor>>>
) {
    fun of(tool: InspectionTool.WholeProject, file: PsiFile): InspectionAttempt<List<ProblemDescriptor>> =
        when (val attempt = attempts[tool.wrapper]) {
            // No selected file has the text that a problem needs.
            null -> InspectionAttempt.Finished(emptyList())
            is InspectionAttempt.Finished ->
                InspectionAttempt.Finished(attempt.result.filter { it.psiElement?.containingFile == file })
            InspectionAttempt.Failed -> InspectionAttempt.Failed
        }

    companion object {
        /** Each inspection takes its own short read actions, so a long run does not stop a write of the IDE. */
        fun of(project: Project, files: List<Path>, profile: InspectionProfileSelection): ProjectInspectionRun =
            ProjectInspectionRun(
                profile.projectTools
                    .filter { tool -> files.any { it.mayContain(tool.requiredText) } }
                    .associate { tool -> tool.wrapper to attempt { profile.wholeProject(tool, project) } }
            )
    }
}

/** A file that Kast cannot read now can have the text later, so only a file that was read excludes it. */
private fun Path.mayContain(text: String): Boolean =
    try {
        text in Files.readAllBytes(this).toString(Charsets.ISO_8859_1)
    } catch (_: IOException) {
        true
    }

internal sealed interface InspectionAttempt<out Result> {
    class Finished<Result>(val result: Result) : InspectionAttempt<Result>

    data object Failed : InspectionAttempt<Nothing>
}

/** An annotator of the platform runs only under the progress of the daemon, so each inspection has it. */
@Suppress("TooGenericExceptionCaught") // An inspection of any plugin can fail with any type, and the answer names it.
private fun <Result> attempt(run: () -> Result): InspectionAttempt<Result> =
    try {
        val result = jobToIndicator(currentThreadContext().job, DaemonProgressIndicator(), run)
        ProgressManager.checkCanceled()
        InspectionAttempt.Finished(result)
    } catch (cancelled: ProcessCanceledException) {
        throw cancelled
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: RuntimeException) {
        Logger.getInstance(InspectionRun::class.java).warn("Kast inspection failed: failure=${failure.javaClass.name}")
        InspectionAttempt.Failed
    }

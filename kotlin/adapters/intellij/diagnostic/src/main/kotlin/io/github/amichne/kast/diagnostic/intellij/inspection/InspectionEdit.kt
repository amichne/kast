package io.github.amichne.kast.diagnostic.intellij.inspection

import com.intellij.codeInsight.intention.IntentionAction
import com.intellij.codeInsight.intention.preview.IntentionPreviewInfo
import com.intellij.codeInsight.intention.preview.IntentionPreviewUtils
import com.intellij.codeInspection.IntentionWrapper
import com.intellij.codeInspection.LocalQuickFix
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.QuickFix
import com.intellij.modcommand.ActionContext
import com.intellij.modcommand.ModChooseAction
import com.intellij.modcommand.ModCommand
import com.intellij.modcommand.ModCommandQuickFix
import com.intellij.modcommand.ModCompositeCommand
import com.intellij.modcommand.ModCopyToClipboard
import com.intellij.modcommand.ModCreateFile
import com.intellij.modcommand.ModDeleteFile
import com.intellij.modcommand.ModDisplayMessage
import com.intellij.modcommand.ModEditOptions
import com.intellij.modcommand.ModHighlight
import com.intellij.modcommand.ModLaunchEditorAction
import com.intellij.modcommand.ModMoveFile
import com.intellij.modcommand.ModNavigate
import com.intellij.modcommand.ModNothing
import com.intellij.modcommand.ModOpenUrl
import com.intellij.modcommand.ModRegisterTabOut
import com.intellij.modcommand.ModShowConflicts
import com.intellij.modcommand.ModStartRename
import com.intellij.modcommand.ModStartTemplate
import com.intellij.modcommand.ModUpdateFileText
import com.intellij.modcommand.ModUpdateReferences
import com.intellij.modcommand.ModUpdateSystemOptions
import com.intellij.openapi.editor.impl.ImaginaryEditor
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.psi.PsiFile
import org.jetbrains.kotlin.psi.KtFile

/** What IntelliJ does to end one problem, computed before any file changes. */
internal sealed interface InspectionEdit {
    data class Computed(val edit: TextEdit) : InspectionEdit

    data class Withheld(val reason: WithheldEdit) : InspectionEdit
}

internal enum class WithheldEdit {
    NO_EDIT,
    NEEDS_CHOICE,
    CHANGES_OTHER_FILES,
    NOT_COMPUTABLE,
}

/** Code Cleanup of IntelliJ applies the first fix of each problem, so Kast does the same. */
internal fun inspectionEdit(problem: ProblemDescriptor, file: KtFile): InspectionEdit =
    when (val fix = problem.fixes?.firstOrNull()) {
        null -> InspectionEdit.Withheld(WithheldEdit.NO_EDIT)
        else ->
            try {
                computeEdit(fix, problem, file)
            } catch (cancelled: ProcessCanceledException) {
                throw cancelled
            } catch (_: RuntimeException) {
                InspectionEdit.Withheld(WithheldEdit.NOT_COMPUTABLE)
            }
    }

private fun computeEdit(fix: QuickFix<*>, problem: ProblemDescriptor, file: KtFile): InspectionEdit =
    when (fix) {
        is ModCommandQuickFix -> commandEdit(fix.perform(file.project, problem), file)
        is IntentionWrapper -> intentionEdit(fix.action, problem, file)
        is LocalQuickFix -> previewEdit(fix, problem, file)
        // The platform interface is open, and a fix for a whole project has no preview.
        else -> InspectionEdit.Withheld(WithheldEdit.NOT_COMPUTABLE)
    }

private fun commandEdit(command: ModCommand, file: KtFile): InspectionEdit {
    val steps = steps(command).map { it.meaning(file) }
    val withheld = steps.filterIsInstance<CommandStep.Withheld>()
    val texts = steps.filterIsInstance<CommandStep.Text>()
    return when {
        withheld.isNotEmpty() -> InspectionEdit.Withheld(withheld.first().reason)
        texts.isEmpty() -> InspectionEdit.Withheld(WithheldEdit.NO_EDIT)
        texts.size > 1 -> InspectionEdit.Withheld(WithheldEdit.NOT_COMPUTABLE)
        else -> editOf(file.text, texts.single().after)
    }
}

private fun steps(command: ModCommand): List<ModCommand> =
    if (command is ModCompositeCommand) command.commands.flatMap(::steps) else listOf(command)

private sealed interface CommandStep {
    data class Text(val after: String) : CommandStep

    data class Withheld(val reason: WithheldEdit) : CommandStep

    /** A step for the editor, such as a caret move or a highlight. The text is complete without it. */
    data object EditorOnly : CommandStep
}

/** The platform closes this set, so a new kind of command stops the build here. */
private fun ModCommand.meaning(file: KtFile): CommandStep =
    when (this) {
        is ModUpdateFileText ->
            when {
                file() != file.virtualFile -> CommandStep.Withheld(WithheldEdit.CHANGES_OTHER_FILES)
                oldText() != file.text -> CommandStep.Withheld(WithheldEdit.NOT_COMPUTABLE)
                else -> CommandStep.Text(newText())
            }
        is ModCreateFile,
        is ModDeleteFile,
        is ModMoveFile -> CommandStep.Withheld(WithheldEdit.CHANGES_OTHER_FILES)
        is ModChooseAction,
        is ModEditOptions<*>,
        is ModShowConflicts,
        is ModStartRename,
        is ModStartTemplate,
        is ModUpdateReferences -> CommandStep.Withheld(WithheldEdit.NEEDS_CHOICE)
        is ModCopyToClipboard,
        is ModDisplayMessage,
        is ModLaunchEditorAction,
        is ModOpenUrl,
        is ModUpdateSystemOptions,
        is ModCompositeCommand -> CommandStep.Withheld(WithheldEdit.NOT_COMPUTABLE)
        is ModHighlight,
        is ModNavigate,
        is ModNothing,
        is ModRegisterTabOut -> CommandStep.EditorOnly
    }

/**
 * An older fix changes the syntax tree itself. The platform runs it on a copy to show a preview, and the text of the
 * copy is then the result. A fix that shows something else than its result has no text to use.
 */
private fun previewEdit(fix: LocalQuickFix, problem: ProblemDescriptor, file: KtFile): InspectionEdit {
    // The platform marks this copy, and a fix that sees the mark does not ask an editor to unlock the file.
    val copy = IntentionPreviewUtils.obtainCopyForPreview(file)
    val preview = fix.generatePreview(file.project, problem.getDescriptorForPreview(copy))
    return if (preview == IntentionPreviewInfo.DIFF || preview == IntentionPreviewInfo.DIFF_NO_TRIM)
        editOf(file.text, copy.text)
    else InspectionEdit.Withheld(WithheldEdit.NOT_COMPUTABLE)
}

/**
 * This fix wraps an action of the editor, which has no preview for a problem. The platform has a form of the action for
 * a copy of the file, and the session keeps the action from starting a write action.
 */
private fun intentionEdit(action: IntentionAction, problem: ProblemDescriptor, file: KtFile): InspectionEdit {
    val project = file.project
    val command = action.asModCommandAction()
    val copy = IntentionPreviewUtils.obtainCopyForPreview(file)
    val onCopy = action.getFileModifierForPreview(copy) as? IntentionAction
    return when {
        command != null -> commandEdit(command.perform(ActionContext.from(problem)), file)
        !action.isAvailable(project, null, file) -> InspectionEdit.Withheld(WithheldEdit.NO_EDIT)
        onCopy == null -> InspectionEdit.Withheld(WithheldEdit.NOT_COMPUTABLE)
        onCopy.getElementToMakeWritable(copy)?.containingFile != copy ->
            InspectionEdit.Withheld(WithheldEdit.CHANGES_OTHER_FILES)
        else -> {
            IntentionPreviewUtils.previewSession(ImaginaryEditor(project, copy.fileDocument)) {
                onCopy.invoke(project, null, copy)
            }
            removeImportsOfOwnPackage(before = file, after = copy)
            editOf(file.text, copy.text)
        }
    }
}

/** On a copy, a replacement also imports its own package, which every file sees without an import. */
private fun removeImportsOfOwnPackage(before: KtFile, after: PsiFile) {
    val earlier = before.importDirectives.map { it.importPath }
    (after as? KtFile)
        ?.importDirectives
        .orEmpty()
        .filter { it.importPath !in earlier && it.aliasName == null && !it.isAllUnder }
        .filter { it.importedFqName?.parent() == before.packageFqName }
        .forEach { it.delete() }
}

private fun editOf(before: String, after: String): InspectionEdit =
    when (val difference = textDifference(before, after)) {
        is TextDifference.Replaced -> InspectionEdit.Computed(difference.edit)
        TextDifference.None -> InspectionEdit.Withheld(WithheldEdit.NO_EDIT)
    }

package io.github.amichne.kast.diagnostic.intellij.inspection

import com.intellij.codeInspection.ExportedInspectionsResultModifier
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemDescriptorBase
import com.intellij.codeInspection.ProblemDescriptorUtil
import com.intellij.openapi.util.TextRange
import com.intellij.xml.util.XmlStringUtil
import io.github.amichne.kast.protocol.contract.CleanupDocument
import io.github.amichne.kast.protocol.contract.InspectionProblemDocument
import io.github.amichne.kast.protocol.contract.InspectionSiteDocument
import java.nio.file.Path
import org.jdom.Element
import org.jetbrains.kotlin.psi.KtFile

/** What a cleanup can do with one problem, before it is compared with the other edits of the file. */
internal sealed interface CleanupEdit {
    data class Computed(val edit: TextEdit) : CleanupEdit

    data class Withheld(val reason: WithheldEdit) : CleanupEdit

    /** IntelliJ does not mark the inspection for Code Cleanup, so Kast does not compute its edit. */
    data object OtherInspection : CleanupEdit
}

/** One problem as IntelliJ describes it. */
internal class NativeProblem(private val inspection: SelectedInspection, private val descriptor: ProblemDescriptor) {
    val rule: String = inspection.rule

    /** A problem of the whole file has no element, so it stands at the start of the file. */
    val range: TextRange =
        (descriptor as? ProblemDescriptorBase)?.textRange ?: descriptor.psiElement?.textRange ?: TextRange.EMPTY_RANGE

    fun edit(file: KtFile): CleanupEdit =
        if (!inspection.tool.wrapper.isCleanupTool) CleanupEdit.OtherInspection
        else
            when (val edit = inspectionEdit(descriptor, file)) {
                is InspectionEdit.Computed -> CleanupEdit.Computed(edit.edit)
                is InspectionEdit.Withheld -> CleanupEdit.Withheld(edit.reason)
            }

    fun document(path: Path, file: KtFile): InspectionProblemDocument {
        val name = inspectionText(inspection.tool.wrapper.displayName, rule)
        return InspectionProblemDocument(
            rule = admittedText(rule),
            name = name,
            severity = inspectionText(inspection.severity, "UNKNOWN"),
            message = inspectionText(message(), name.value),
            site =
                InspectionSiteDocument(
                    file = admittedText(path.toString()),
                    line = file.text.take(range.startOffset).count { it == '\n' } + 1,
                    start = admittedOffset(range.startOffset),
                    end = admittedOffset(range.endOffset),
                ),
        )
    }

    private fun message(): String =
        XmlStringUtil.stripHtml(ProblemDescriptorUtil.renderDescriptionMessage(descriptor, descriptor.psiElement)) +
            trace().joinToString("") { "\n$it" }

    /** An inspection of calls gives the path to its problem only in the form that the IDE exports. */
    private fun trace(): List<String> =
        when (descriptor) {
            is ExportedInspectionsResultModifier ->
                Element("problem")
                    .also(descriptor::modifyResult)
                    .getChildren("trace")
                    .flatMap { it.children }
                    .map { call ->
                        listOfNotNull(call.getAttributeValue("fq_name"), call.getAttributeValue("file_and_line"))
                            .joinToString(" at ")
                    }
            else -> emptyList()
        }
}

internal fun CleanupEdit.document(): CleanupDocument =
    when (this) {
        is CleanupEdit.Computed -> CleanupDocument.AVAILABLE
        CleanupEdit.OtherInspection -> CleanupDocument.NOT_A_CLEANUP_INSPECTION
        is CleanupEdit.Withheld ->
            when (reason) {
                WithheldEdit.NO_EDIT -> CleanupDocument.NO_EDIT
                WithheldEdit.NEEDS_CHOICE -> CleanupDocument.NEEDS_CHOICE
                WithheldEdit.CHANGES_OTHER_FILES -> CleanupDocument.CHANGES_OTHER_FILES
                WithheldEdit.NOT_COMPUTABLE -> CleanupDocument.NOT_COMPUTABLE
            }
    }

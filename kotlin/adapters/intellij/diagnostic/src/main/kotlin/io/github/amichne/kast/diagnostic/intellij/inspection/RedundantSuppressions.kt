package io.github.amichne.kast.diagnostic.intellij.inspection

import com.intellij.codeInspection.InspectionEngine
import com.intellij.codeInspection.InspectionManager
import com.intellij.codeInspection.LanguageInspectionSuppressors
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemHighlightType
import com.intellij.codeInspection.RedundantSuppressionDetector
import com.intellij.codeInspection.ex.InspectionElementsMerger
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.PairProcessor
import org.jetbrains.kotlin.idea.KotlinLanguage
import org.jetbrains.kotlin.psi.KtFile

/**
 * Finds each `@Suppress` that hides nothing. The platform can do this too, but it then also reports the suppression of
 * an inspection that reads the whole project, such as `RunBlocking`, and a cleanup would remove a suppression that the
 * source needs.
 *
 * Only a suppressed inspection that reads the syntax tree can show that its suppression is redundant. Kast says nothing
 * about the name of a compiler warning or of an inspection that runs in another way.
 */
internal fun InspectionProfileSelection.redundantSuppressions(
    tool: InspectionTool.Suppressions,
    file: KtFile,
): List<ProblemDescriptor> =
    LanguageInspectionSuppressors.INSTANCE.allForLanguage(KotlinLanguage.INSTANCE)
        .filterIsInstance<RedundantSuppressionDetector>()
        .flatMap { detector ->
            suppressions(file, detector)
                .filterNot { tool.inspection.IGNORE_ALL && it.id.equals("ALL", ignoreCase = true) }
                .groupBy { it.id }
                .flatMap { (id, places) -> redundant(file, detector, id, places) }
        }

private class Suppression(val id: String, val scope: PsiElement)

private fun suppressions(file: KtFile, detector: RedundantSuppressionDetector): List<Suppression> =
    PsiTreeUtil.collectElements(file) { true }
        .flatMap { element ->
            detector
                .getSuppressionIds(element)
                .orEmpty()
                .split(',', ' ')
                .filter { it.isNotBlank() }
                .distinct()
                .map {
                    Suppression(it, element)
                }
        }

private fun InspectionProfileSelection.redundant(
    file: KtFile,
    detector: RedundantSuppressionDetector,
    id: String,
    places: List<Suppression>,
): List<ProblemDescriptor> {
    val reporting = reporting(file, id)
    val hidden =
        InspectionEngine.inspectEx(
                (reporting + reporting.mapNotNull { mainTool(it, file) }).distinct(),
                file,
                file.textRange,
                file.textRange,
                false,
                true,
                false,
                PairProcessor.alwaysTrue(),
            )
            .values
            .flatten()
            .mapNotNull { it.psiElement }
    return places
        .filter { reporting.isNotEmpty() }
        .filter { place -> hidden.none { detector.isSuppressionFor(place.scope, it, id) } }
        .map { place ->
            InspectionManager.getInstance(file.project)
                .createProblemDescriptor(
                    place.scope,
                    detector.getHighlightingRange(place.scope, id),
                    "Redundant suppression of '$id'",
                    ProblemHighlightType.LIKE_UNUSED_SYMBOL,
                    false,
                    detector.createRemoveRedundantSuppressionFix(id),
                )
        }
}

/** The inspections that a suppression with this name hides, also when the profile turns them off. */
private fun InspectionProfileSelection.reporting(file: KtFile, id: String): List<LocalInspectionToolWrapper> {
    val merged = InspectionElementsMerger.getMergedToolNames(id)
    return native
        .getInspectionTools(file)
        .map { it.support() }
        .filterIsInstance<InspectionToolSupport.Supported>()
        .map { it.tool }
        .filterIsInstance<InspectionTool.SyntaxTree>()
        .map { it.wrapper }
        .filter { it.isApplicable(KotlinLanguage.INSTANCE) }
        .filter { id == it.id || id == it.tool.alternativeID || it.shortName in merged }
}

private fun InspectionProfileSelection.mainTool(
    tool: LocalInspectionToolWrapper,
    file: KtFile,
): LocalInspectionToolWrapper? = tool.mainToolId?.let { native.getToolById(it, file) } as? LocalInspectionToolWrapper

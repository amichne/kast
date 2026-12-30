package io.github.amichne.kast.diagnostic.intellij.inspection

import com.intellij.codeInspection.ex.GlobalInspectionToolWrapper
import com.intellij.codeInspection.ex.InspectionElementsMerger
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.codeInspection.ex.InspectionToolRegistrar
import com.intellij.codeInspection.ex.InspectionToolWrapper
import com.intellij.codeInspection.ex.LocalInspectionToolWrapper
import com.intellij.codeInspection.ex.Tools
import com.intellij.codeInspection.ex.ToolsImpl
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.InvalidDataException
import com.intellij.openapi.util.JDOMUtil
import com.intellij.psi.PsiFile
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.InspectionProfileProblem
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.SkippedInspectionDocument
import io.github.amichne.kast.protocol.contract.SkippedInspectionReason
import java.io.IOException
import org.jdom.Element
import org.jdom.JDOMException
import org.jetbrains.kotlin.idea.KotlinLanguage

/**
 * One inspection profile in memory. It never enters the profiles of the IDE, so the IDE settings do not change what a
 * request asks for, and a request does not change the IDE.
 */
class InspectionProfileSelection
private constructor(
    internal val name: ProtocolText,
    private val runnable: List<RunnableInspection>,
    /** The enabled inspections that can give no answer for Kotlin source, whatever the file is. */
    internal val skipped: List<SkippedInspectionDocument>,
) {
    internal val size: Int
        get() = runnable.size

    /** The inspections that the profile enables for [file], after its scopes. */
    internal fun forFile(file: PsiFile): List<SelectedInspection> = runnable.mapNotNull { it.forFile(file) }

    companion object {
        /**
         * Proof transition: `ProtocolText -> Refinement<InspectionProfileSelection, InspectionProfileProblem>`.
         *
         * Establishes that IntelliJ read the profile and that it enables at least one inspection for Kotlin source. An
         * enabled inspection that this installation cannot run is in [skipped] and never absent without a word.
         */
        fun admit(
            profile: ProtocolText,
            project: Project,
        ): Refinement<InspectionProfileSelection, InspectionProfileProblem> {
            val root =
                try {
                    JDOMUtil.load(profile.value)
                } catch (_: JDOMException) {
                    return Refinement.Rejected(InspectionProfileProblem.MALFORMED_XML)
                } catch (_: IOException) {
                    return Refinement.Rejected(InspectionProfileProblem.MALFORMED_XML)
                }
            val element =
                when (val found = profileElement(root)) {
                    is Refinement.Refined -> found.value
                    is Refinement.Rejected -> return found
                }
            // The type selects the constructor. Without a base profile, IntelliJ uses the defaults of each inspection.
            val noBase: InspectionProfileImpl? = null
            val native = InspectionProfileImpl(UNNAMED_PROFILE, InspectionToolRegistrar.getInstance(), noBase)
            try {
                native.readExternal(element)
            } catch (_: InvalidDataException) {
                return Refinement.Rejected(InspectionProfileProblem.NOT_A_PROFILE)
            }
            native.initInspectionTools(project)
            return select(native, element, project)
        }

        /** A project keeps its profile inside a component. Without the version, IntelliJ matches no inspection. */
        private fun profileElement(root: Element): Refinement<Element, InspectionProfileProblem> {
            val candidates = if (root.name == "component") root.getChildren("profile") else listOf(root)
            val profile = candidates.singleOrNull { it.name == "profile" && it.getAttributeValue("version") == "1.0" }
            return if (profile == null) Refinement.Rejected(InspectionProfileProblem.NOT_A_PROFILE)
            else Refinement.Refined(profile)
        }

        private fun select(
            native: InspectionProfileImpl,
            element: Element,
            project: Project,
        ): Refinement<InspectionProfileSelection, InspectionProfileProblem> {
            val classified =
                native.getAllEnabledInspectionTools(project).filterIsInstance<ToolsImpl>().map { classify(it, project) }
            val runnable = classified.filterIsInstance<InspectionSupport.Runnable>()
            val skipped =
                classified.filterIsInstance<InspectionSupport.Unsupported>().map { skipped(it.rule, it.reason) } +
                    unavailable(native, element)
            return if (runnable.isEmpty() && skipped.isEmpty())
                Refinement.Rejected(InspectionProfileProblem.NOTHING_ENABLED)
            else
                Refinement.Refined(
                    InspectionProfileSelection(
                        name = inspectionText(native.name, UNNAMED_PROFILE),
                        runnable = runnable.map { it.inspection },
                        skipped = skipped.sortedBy { it.rule.value },
                    )
                )
        }

        /** IntelliJ keeps the settings of an inspection that it does not know, and never says that it cannot run it. */
        private fun unavailable(native: InspectionProfileImpl, element: Element): List<SkippedInspectionDocument> {
            val known =
                native.tools.map { it.shortName }.toSet() +
                    InspectionElementsMerger.EP_NAME.extensionList.flatMap { it.sourceToolNames.toList() }
            return element
                .getChildren("inspection_tool")
                .filter { it.getAttributeValue("enabled").toBoolean() }
                .mapNotNull { it.getAttributeValue("class") }
                .filter { it.isNotBlank() && it !in known }
                .distinct()
                .map { skipped(it, SkippedInspectionReason.UNAVAILABLE) }
        }

        private fun skipped(rule: String, reason: SkippedInspectionReason) =
            SkippedInspectionDocument(inspectionText(rule, UNNAMED_PROFILE), reason)
    }
}

/** One inspection for one file, with the level that the profile gives it there. */
internal class SelectedInspection(val tool: LocalInspectionToolWrapper, val severity: String)

/** One enabled inspection that reads a single file. */
internal class RunnableInspection(private val tools: ToolsImpl) {
    val rule: String
        get() = tools.shortName

    fun forFile(file: PsiFile): SelectedInspection? =
        when (val local = localInspection(tools.getEnabledTool(file, true))) {
            is LocalInspection.Found -> SelectedInspection(local.tool, tools.getLevel(file).name)
            LocalInspection.NeedsWholeProject,
            LocalInspection.Disabled -> null
        }
}

private sealed interface InspectionSupport {
    class Runnable(val inspection: RunnableInspection) : InspectionSupport

    class Unsupported(val rule: String, val reason: SkippedInspectionReason) : InspectionSupport

    data object OtherLanguage : InspectionSupport
}

private fun classify(tools: ToolsImpl, project: Project): InspectionSupport =
    when (val local = localInspection(tools.tool)) {
        LocalInspection.Disabled -> InspectionSupport.OtherLanguage
        LocalInspection.NeedsWholeProject ->
            if (tools.tool.isApplicable(KotlinLanguage.INSTANCE))
                InspectionSupport.Unsupported(tools.shortName, SkippedInspectionReason.NEEDS_WHOLE_PROJECT)
            else InspectionSupport.OtherLanguage
        is LocalInspection.Found ->
            when {
                !local.tool.isApplicable(KotlinLanguage.INSTANCE) -> InspectionSupport.OtherLanguage
                local.tool.isUnfair ->
                    InspectionSupport.Unsupported(tools.shortName, SkippedInspectionReason.EDITOR_ONLY)
                else -> supportIn(namedScopes(tools, project), tools)
            }
    }

private fun supportIn(scopes: NamedScopes, tools: ToolsImpl): InspectionSupport =
    when (scopes) {
        NamedScopes.UNDEFINED -> InspectionSupport.Unsupported(tools.shortName, SkippedInspectionReason.SCOPE_UNDEFINED)
        NamedScopes.DEFINED -> InspectionSupport.Runnable(RunnableInspection(tools))
    }

private enum class NamedScopes {
    DEFINED,
    UNDEFINED,
}

/**
 * IntelliJ ignores a scope that it cannot find. The scope can be one where the profile disables the inspection, and a
 * cleanup would then change files that the profile protects. So such an inspection does not run at all.
 */
private fun namedScopes(tools: Tools, project: Project): NamedScopes =
    if (tools.tools.all { it == tools.defaultState || it.getScope(project) != null }) NamedScopes.DEFINED
    else NamedScopes.UNDEFINED

private sealed interface LocalInspection {
    class Found(val tool: LocalInspectionToolWrapper) : LocalInspection

    /** An inspection of the whole project that has no part for a single file. */
    data object NeedsWholeProject : LocalInspection

    data object Disabled : LocalInspection
}

private fun localInspection(tool: InspectionToolWrapper<*, *>?): LocalInspection =
    when (tool) {
        null -> LocalInspection.Disabled
        is LocalInspectionToolWrapper -> LocalInspection.Found(tool)
        is GlobalInspectionToolWrapper ->
            when (val shared = tool.sharedLocalInspectionToolWrapper) {
                null -> LocalInspection.NeedsWholeProject
                else -> LocalInspection.Found(shared)
            }
        // The platform class is open. A kind that Kast does not know has no part that Kast can run on one file.
        else -> LocalInspection.NeedsWholeProject
    }

private const val UNNAMED_PROFILE = "unnamed"

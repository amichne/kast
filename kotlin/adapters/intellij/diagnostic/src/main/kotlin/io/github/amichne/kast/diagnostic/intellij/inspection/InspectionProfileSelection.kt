package io.github.amichne.kast.diagnostic.intellij.inspection

import com.intellij.codeInspection.ex.InspectionElementsMerger
import com.intellij.codeInspection.ex.InspectionProfileImpl
import com.intellij.codeInspection.ex.InspectionToolRegistrar
import com.intellij.codeInspection.ex.InspectionToolWrapper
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
    /** The enabled inspections that check modules, libraries or directories. */
    internal val outsideFiles: List<ProtocolText>,
    /** The profile that an inspection of the platform reads while it runs. */
    internal val native: InspectionProfileImpl,
) {
    internal val size: Int
        get() = runnable.size

    /** The inspections that the profile enables for [file], after its scopes. */
    internal fun forFile(file: PsiFile): List<SelectedInspection> = runnable.mapNotNull { it.forFile(file) }

    internal val projectTools: List<InspectionTool.WholeProject>
        get() = runnable.flatMap { it.projectTools() }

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
                        outsideFiles =
                            classified
                                .filterIsInstance<InspectionSupport.OutsideFiles>()
                                .map { it.rule }
                                .sorted()
                                .map {
                                    admittedText(it)
                                },
                        native = native,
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
internal class SelectedInspection(val tool: InspectionTool, val severity: String) {
    val rule: String
        get() = tool.wrapper.shortName
}

/** One enabled inspection that can report a problem in a Kotlin file. */
internal class RunnableInspection(private val tools: ToolsImpl) {
    fun forFile(file: PsiFile): SelectedInspection? =
        when (val support = tools.getEnabledTool(file, true)?.support()) {
            is InspectionToolSupport.Supported -> SelectedInspection(support.tool, tools.getLevel(file).name)
            is InspectionToolSupport.Unsupported,
            InspectionToolSupport.OutsideFiles,
            null -> null
        }

    /** A profile can give a scope its own options, so each enabled state has its own run. */
    fun projectTools(): List<InspectionTool.WholeProject> =
        tools.tools
            .filter { it.isEnabled }
            .map { it.tool.support() }
            .filterIsInstance<InspectionToolSupport.Supported>()
            .map { it.tool }
            .filterIsInstance<InspectionTool.WholeProject>()
}

private sealed interface InspectionSupport {
    class Runnable(val inspection: RunnableInspection) : InspectionSupport

    class Unsupported(val rule: String, val reason: SkippedInspectionReason) : InspectionSupport

    class OutsideFiles(val rule: String) : InspectionSupport

    data object OtherLanguage : InspectionSupport
}

private fun classify(tools: ToolsImpl, project: Project): InspectionSupport {
    val support = tools.tool.support()
    return if (!support.language(tools.tool).isApplicable(KotlinLanguage.INSTANCE)) InspectionSupport.OtherLanguage
    else
        when (support) {
            is InspectionToolSupport.Supported ->
                when (namedScopes(tools, project)) {
                    NamedScopes.DEFINED -> InspectionSupport.Runnable(RunnableInspection(tools))
                    NamedScopes.UNDEFINED ->
                        InspectionSupport.Unsupported(tools.shortName, SkippedInspectionReason.SCOPE_UNDEFINED)
                }
            is InspectionToolSupport.Unsupported -> InspectionSupport.Unsupported(tools.shortName, support.reason)
            InspectionToolSupport.OutsideFiles -> InspectionSupport.OutsideFiles(tools.shortName)
        }
}

/** The part that runs on a file can have a narrower language than the inspection that a profile names. */
private fun InspectionToolSupport.language(named: InspectionToolWrapper<*, *>): InspectionToolWrapper<*, *> =
    when (this) {
        is InspectionToolSupport.Supported -> tool.wrapper
        is InspectionToolSupport.Unsupported,
        InspectionToolSupport.OutsideFiles -> named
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
    if (tools.tools.all { it == tools.defaultState || definesScope(project, it.scopeName) }) NamedScopes.DEFINED
    else NamedScopes.UNDEFINED

private const val UNNAMED_PROFILE = "unnamed"

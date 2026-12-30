@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.diagnostic.intellij.inspection

import com.intellij.codeInspection.InspectionEngine
import com.intellij.codeInspection.ProblemDescriptor
import com.intellij.codeInspection.ProblemDescriptorBase
import com.intellij.codeInspection.ProblemDescriptorUtil
import com.intellij.openapi.application.readAction
import com.intellij.openapi.diagnostic.Logger
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.blockingContextToIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import com.intellij.util.PairProcessor
import com.intellij.xml.util.XmlStringUtil
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.protocol.contract.CleanupDocument
import io.github.amichne.kast.protocol.contract.InspectionFileGapReason
import io.github.amichne.kast.protocol.contract.InspectionFindingDocument
import io.github.amichne.kast.protocol.contract.InspectionProblemDocument
import io.github.amichne.kast.protocol.contract.InspectionSiteDocument
import io.github.amichne.kast.protocol.contract.MAX_PROTOCOL_ITEMS
import io.github.amichne.kast.workspace.intellij.read.IntellijModuleIdentity
import io.github.amichne.kast.workspace.intellij.read.IntellijModuleJdkBindings
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectFileClassification
import io.github.amichne.kast.workspace.intellij.read.IntellijProjectFileIndexClassifier
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkBinding
import io.github.amichne.kast.workspace.intellij.read.ModuleJdkLookup
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import org.jetbrains.kotlin.analysis.api.KaSession
import org.jetbrains.kotlin.analysis.api.components.KaDiagnosticCheckerFilter
import org.jetbrains.kotlin.analysis.api.diagnostics.KaSeverity
import org.jetbrains.kotlin.analysis.api.projectStructure.KaDanglingFileResolutionMode
import org.jetbrains.kotlin.analysis.api.session.analyze
import org.jetbrains.kotlin.analysis.api.session.analyzeCopy
import org.jetbrains.kotlin.psi.KtFile
import org.jetbrains.kotlin.psi.KtPsiFactory

/** Runs the inspections of IntelliJ on files of an open project, and computes their edits. It writes no file. */
class IntellijInspections(private val project: Project, private val limits: ReadLimits) {
    /**
     * Inspects [files] in order, each in its own read action. The answer has a fixed number of places for problems.
     * When it is full, each file that is left has a gap, so the caller sees that problems can be missing.
     */
    suspend fun inspect(
        files: List<Path>,
        profile: InspectionProfileSelection,
        purpose: InspectionPurpose,
    ): InspectedFiles {
        val inspected = mutableListOf<FileInspection>()
        var places = MAX_PROTOCOL_ITEMS
        for (path in files) {
            val room = places
            val next =
                if (room == 0) FileInspection.NotInspected(path, InspectionFileGapReason.ANSWER_FULL)
                else readAction { InspectionFileRead(project, limits, profile, purpose, room).read(path) }
            places -= next.problems()
            inspected += next
        }
        return InspectedFiles(profile, inspected)
    }
}

private fun FileInspection.problems(): Int =
    when (this) {
        is FileInspection.NotInspected -> 0
        is FileInspection.Inspected ->
            findings.size +
                when (cleanup) {
                    FileCleanup.None -> 0
                    is FileCleanup.Edited -> cleanup.applied.size
                }
    }

/** One attempt inside one read action. A write action of the IDE cancels it, and the next attempt starts again. */
private class InspectionFileRead(
    private val project: Project,
    private val limits: ReadLimits,
    private val profile: InspectionProfileSelection,
    private val purpose: InspectionPurpose,
    private val room: Int,
) {
    fun read(path: Path): FileInspection =
        when (val opened = open(path)) {
            is OpenedSource.Missing -> FileInspection.NotInspected(path, opened.reason)
            is OpenedSource.Ready -> inspect(path, opened)
        }

    private fun open(path: Path): OpenedSource {
        val file =
            LocalFileSystem.getInstance().findFileByNioFile(path)?.takeIf { it.isValid && !it.isDirectory }
                ?: return OpenedSource.Missing(InspectionFileGapReason.SOURCE_UNAVAILABLE)
        val source =
            PsiManager.getInstance(project).findFile(file) as? KtFile
                ?: return OpenedSource.Missing(InspectionFileGapReason.SOURCE_UNAVAILABLE)
        if (!hasJdk(file)) return OpenedSource.Missing(InspectionFileGapReason.MODULE_JDK_UNAVAILABLE)
        val bytes =
            try {
                Files.readAllBytes(path)
            } catch (_: IOException) {
                return OpenedSource.Missing(InspectionFileGapReason.SOURCE_UNAVAILABLE)
            }
        return when (val decoded = SourceText.decode(bytes)) {
            is SourceTextDecoding.Decoded ->
                if (decoded.source.text == source.text) OpenedSource.Ready(source, decoded.source, bytes)
                else OpenedSource.Missing(InspectionFileGapReason.SOURCE_DIFFERS_FROM_DISK)
            SourceTextDecoding.NotUnicode -> OpenedSource.Missing(InspectionFileGapReason.SOURCE_DIFFERS_FROM_DISK)
        }
    }

    /** Without the JDK of the module, a type is unknown and an inspection reports the broken model. */
    private fun hasJdk(file: VirtualFile): Boolean =
        when (val owner = IntellijProjectFileIndexClassifier.classify(project, file, limits)) {
            is IntellijProjectFileClassification.Source -> hasJdk(owner.module)
            is IntellijProjectFileClassification.NotSource,
            is IntellijProjectFileClassification.Library,
            is IntellijProjectFileClassification.Rejected -> false
        }

    private fun hasJdk(module: IntellijModuleIdentity): Boolean =
        when (val lookup = IntellijModuleJdkBindings.observe(project, module)) {
            is ModuleJdkLookup.Observed ->
                when (lookup.binding) {
                    is ModuleJdkBinding.Resolved,
                    is ModuleJdkBinding.NotRequired -> true
                    is ModuleJdkBinding.Unresolved -> false
                }
            ModuleJdkLookup.ModuleUnavailable -> false
        }

    private fun inspect(path: Path, opened: OpenedSource.Ready): FileInspection {
        val file = opened.file
        val run = InspectionRun.of(file, profile.forFile(file))
        val full = run.problems.size > room
        val problems = run.problems.take(room)
        val compiles = analyze(file) { compiles(contextOf<KaSession>(), file) }
        val gaps = buildSet {
            if (!compiles) add(InspectionFileGapReason.COMPILER_ERRORS)
            if (run.failed.isNotEmpty()) add(InspectionFileGapReason.INSPECTION_FAILED)
            if (full) add(InspectionFileGapReason.ANSWER_FULL)
        }
        val edits = problems.map { it.edit(file) }
        return when (purpose) {
            InspectionPurpose.REPORT ->
                FileInspection.Inspected(
                    path = path,
                    findings =
                        problems
                            .zip(edits) { problem, edit ->
                                InspectionFindingDocument(problem.document(path, file), edit.document())
                            }
                            .inFileOrder(),
                    gaps = gaps,
                    cleanup = FileCleanup.None,
                    failedRules = run.failed,
                )
            InspectionPurpose.CLEANUP -> FileCleanupRead(path, opened, problems, edits).answer(gaps, run.failed)
        }
    }
}

/** Chooses the edits of one inspected file and makes its new text. */
private class FileCleanupRead(
    private val path: Path,
    private val opened: OpenedSource.Ready,
    private val problems: List<NativeProblem>,
    private val edits: List<CleanupEdit>,
) {
    private val file = opened.file

    fun answer(gaps: Set<InspectionFileGapReason>, failed: Set<String>): FileInspection.Inspected {
        val proposed = edits.mapIndexedNotNull { index, edit ->
            when (edit) {
                is CleanupEdit.Computed -> ProposedCleanup(index, problems[index].rule, edit.edit)
                CleanupEdit.OtherInspection,
                is CleanupEdit.Withheld -> null
            }
        }
        return when (val target = target(gaps)) {
            is CleanupTarget.Writable -> {
                val decisions = selectCleanups(proposed) { compilesWith(it) }.mapKeys { it.key.finding }
                val applied = proposed.filter { decisions[it.finding] == CleanupDecision.APPLIED }
                inspected(
                    gaps = gaps,
                    failed = failed,
                    remaining = { index, edit -> decisions[index]?.document() ?: edit.document() },
                    applied = applied.map { it.finding }.toSet(),
                    cleanup = cleanup(applied, target.lineEnds),
                )
            }
            is CleanupTarget.Protected ->
                inspected(
                    // A file without an edit misses nothing, so only a real edit makes this a gap.
                    gaps = if (proposed.isEmpty()) gaps else gaps + target.reason,
                    failed = failed,
                    remaining = { _, edit ->
                        when (edit) {
                            is CleanupEdit.Computed -> CleanupDocument.FILE_NOT_CLEANED
                            CleanupEdit.OtherInspection,
                            is CleanupEdit.Withheld -> edit.document()
                        }
                    },
                    applied = emptySet(),
                    cleanup = FileCleanup.None,
                )
        }
    }

    private fun target(gaps: Set<InspectionFileGapReason>): CleanupTarget =
        when (val ends = opened.source.lineEnds) {
            LineEnds.Mixed -> CleanupTarget.Protected(InspectionFileGapReason.MIXED_LINE_ENDS)
            is LineEnds.Uniform ->
                when {
                    InspectionFileGapReason.COMPILER_ERRORS in gaps ->
                        CleanupTarget.Protected(InspectionFileGapReason.COMPILER_ERRORS)
                    !Files.isWritable(path) -> CleanupTarget.Protected(InspectionFileGapReason.READ_ONLY)
                    else -> CleanupTarget.Writable(ends)
                }
        }

    private fun cleanup(applied: List<ProposedCleanup>, lineEnds: LineEnds.Uniform): FileCleanup =
        if (applied.isEmpty()) FileCleanup.None
        else
            FileCleanup.Edited(
                inspected = opened.bytes,
                cleaned = opened.source.encode(file.text.withEdits(applied.map { it.edit }), lineEnds),
                applied = applied.map { problems[it.finding].document(path, file) },
            )

    private fun inspected(
        gaps: Set<InspectionFileGapReason>,
        failed: Set<String>,
        remaining: (Int, CleanupEdit) -> CleanupDocument,
        applied: Set<Int>,
        cleanup: FileCleanup,
    ): FileInspection.Inspected =
        FileInspection.Inspected(
            path = path,
            findings =
                edits
                    .withIndex()
                    .filter { it.index !in applied }
                    .map { (index, edit) ->
                        InspectionFindingDocument(problems[index].document(path, file), remaining(index, edit))
                    }
                    .inFileOrder(),
            gaps = gaps,
            cleanup = cleanup,
            failedRules = failed,
        )

    /** The file compiles before the edits, so each error of the copy comes from them. */
    private fun compilesWith(edits: List<TextEdit>): Boolean {
        val copy =
            KtPsiFactory(file.project, false).createFile(file.name, file.text.withEdits(edits)).also {
                it.originalFile = file
            }
        return analyzeCopy(copy, KaDanglingFileResolutionMode.PREFER_SELF) { compiles(contextOf<KaSession>(), copy) }
    }
}

private sealed interface CleanupTarget {
    data class Writable(val lineEnds: LineEnds.Uniform) : CleanupTarget

    data class Protected(val reason: InspectionFileGapReason) : CleanupTarget
}

private sealed interface OpenedSource {
    /** [source] is the text of [bytes], and the syntax tree of [file] has exactly this text. */
    class Ready(val file: KtFile, val source: SourceText, val bytes: ByteArray) : OpenedSource

    data class Missing(val reason: InspectionFileGapReason) : OpenedSource
}

private fun compiles(session: KaSession, file: KtFile): Boolean =
    with(session) {
        file.collectDiagnostics(KaDiagnosticCheckerFilter.ONLY_COMMON_CHECKERS).none {
            it.severity == KaSeverity.ERROR
        }
    }

/** What the inspections of one file reported, and which of them stopped with a failure. */
private class InspectionRun(val problems: List<NativeProblem>, val failed: Set<String>) {
    companion object {
        fun of(file: KtFile, selected: List<SelectedInspection>): InspectionRun =
            when (val together = attempt(file, selected)) {
                is InspectionAttempt.Finished -> InspectionRun(together.problems, emptySet())
                // One failure ends the whole pass, so each inspection runs alone to keep the findings of the others.
                InspectionAttempt.Failed -> separately(file, selected)
            }

        private fun separately(file: KtFile, selected: List<SelectedInspection>): InspectionRun {
            val problems = mutableListOf<NativeProblem>()
            val failed = mutableSetOf<String>()
            for (inspection in selected) {
                when (val alone = attempt(file, listOf(inspection))) {
                    is InspectionAttempt.Finished -> problems += alone.problems
                    InspectionAttempt.Failed -> failed += inspection.tool.shortName
                }
            }
            return InspectionRun(problems.sorted(), failed)
        }

        @Suppress(
            "TooGenericExceptionCaught"
        ) // An inspection of any plugin can fail with any type, and the answer names it.
        private fun attempt(file: KtFile, selected: List<SelectedInspection>): InspectionAttempt =
            try {
                val range = TextRange(0, file.textLength)
                val byTool = selected.associateBy { it.tool }
                val found = blockingContextToIndicator {
                    InspectionEngine.inspectEx(
                        selected.map { it.tool },
                        file,
                        range,
                        range,
                        false,
                        false,
                        true,
                        PairProcessor.alwaysTrue(),
                    )
                }
                ProgressManager.checkCanceled()
                InspectionAttempt.Finished(
                    found
                        .flatMap { (tool, problems) -> problems.map { NativeProblem(byTool.getValue(tool), it) } }
                        .sorted()
                )
            } catch (cancelled: ProcessCanceledException) {
                throw cancelled
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (failure: RuntimeException) {
                log.warn("Kast inspection failed: count=${selected.size} failure=${failure.javaClass.name}")
                InspectionAttempt.Failed
            }

        /** IntelliJ runs inspections in parallel, so their order is not stable. */
        private fun List<NativeProblem>.sorted(): List<NativeProblem> =
            sortedWith(compareBy({ it.range.startOffset }, { it.range.endOffset }, { it.rule }))

        private val log: Logger = Logger.getInstance(IntellijInspections::class.java)
    }
}

private sealed interface InspectionAttempt {
    class Finished(val problems: List<NativeProblem>) : InspectionAttempt

    data object Failed : InspectionAttempt
}

/** What a cleanup can do with one problem, before it is compared with the other edits of the file. */
private sealed interface CleanupEdit {
    data class Computed(val edit: TextEdit) : CleanupEdit

    data class Withheld(val reason: WithheldEdit) : CleanupEdit

    /** IntelliJ does not mark the inspection for Code Cleanup, so Kast does not compute its edit. */
    data object OtherInspection : CleanupEdit
}

private class NativeProblem(private val inspection: SelectedInspection, private val descriptor: ProblemDescriptor) {
    val rule: String = inspection.tool.shortName

    /** A problem of the whole file has no element, so it stands at the start of the file. */
    val range: TextRange =
        (descriptor as? ProblemDescriptorBase)?.textRange ?: descriptor.psiElement?.textRange ?: TextRange.EMPTY_RANGE

    fun edit(file: KtFile): CleanupEdit =
        if (!inspection.tool.isCleanupTool) CleanupEdit.OtherInspection
        else
            when (val edit = inspectionEdit(descriptor, file)) {
                is InspectionEdit.Computed -> CleanupEdit.Computed(edit.edit)
                is InspectionEdit.Withheld -> CleanupEdit.Withheld(edit.reason)
            }

    fun document(path: Path, file: KtFile): InspectionProblemDocument {
        val name = inspectionText(inspection.tool.displayName, rule)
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
        XmlStringUtil.stripHtml(ProblemDescriptorUtil.renderDescriptionMessage(descriptor, descriptor.psiElement))
}

private fun CleanupEdit.document(): CleanupDocument =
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

private fun CleanupDecision.document(): CleanupDocument =
    when (this) {
        CleanupDecision.APPLIED -> CleanupDocument.AVAILABLE
        CleanupDecision.OVERLAPS -> CleanupDocument.OVERLAPS_ANOTHER_EDIT
        CleanupDecision.BREAKS_COMPILATION -> CleanupDocument.NEW_COMPILER_ERROR
    }

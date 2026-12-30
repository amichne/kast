@file:OptIn(org.jetbrains.kotlin.analysis.api.KaExperimentalApi::class)

package io.github.amichne.kast.diagnostic.intellij.inspection

import com.intellij.openapi.application.readAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.psi.PsiManager
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.protocol.contract.CleanupDocument
import io.github.amichne.kast.protocol.contract.InspectionFileGapReason
import io.github.amichne.kast.protocol.contract.InspectionFindingDocument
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
        val request = InspectionFileRequest(profile, ProjectInspectionRun.of(project, files, profile), purpose)
        for (path in files) {
            val room = places
            val next =
                if (room == 0) FileInspection.NotInspected(path, InspectionFileGapReason.ANSWER_FULL)
                else readAction { InspectionFileRead(project, limits, request, room).read(path) }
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

/** What stays the same for each file of one request. */
private class InspectionFileRequest(
    val profile: InspectionProfileSelection,
    val wholeProject: ProjectInspectionRun,
    val purpose: InspectionPurpose,
)

/** One attempt inside one read action. A write action of the IDE cancels it, and the next attempt starts again. */
private class InspectionFileRead(
    private val project: Project,
    private val limits: ReadLimits,
    private val request: InspectionFileRequest,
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
            SourceTextDecoding.NotUnicode -> OpenedSource.Missing(InspectionFileGapReason.NOT_UTF_8)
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
        val run = InspectionRun.of(file, request.profile, request.wholeProject)
        val full = run.problems.size > room
        val problems = run.problems.take(room)
        val compiles = analyze(file) { compiles(contextOf<KaSession>(), file) }
        val gaps = buildSet {
            if (!compiles) add(InspectionFileGapReason.COMPILER_ERRORS)
            if (run.failed.isNotEmpty()) add(InspectionFileGapReason.INSPECTION_FAILED)
            if (full) add(InspectionFileGapReason.ANSWER_FULL)
        }
        val edits = problems.map { it.edit(file) }
        return when (request.purpose) {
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

private fun CleanupDecision.document(): CleanupDocument =
    when (this) {
        CleanupDecision.APPLIED -> CleanupDocument.AVAILABLE
        CleanupDecision.OVERLAPS -> CleanupDocument.OVERLAPS_ANOTHER_EDIT
        CleanupDecision.BREAKS_COMPILATION -> CleanupDocument.NEW_COMPILER_ERROR
    }

package io.github.amichne.kast.diagnostic.intellij.inspection

import io.github.amichne.kast.protocol.contract.InspectionFileGapDocument
import io.github.amichne.kast.protocol.contract.InspectionFileGapReason
import io.github.amichne.kast.protocol.contract.InspectionGapsDocument
import io.github.amichne.kast.protocol.contract.InspectionRunResult
import io.github.amichne.kast.protocol.contract.MAX_PROTOCOL_ITEMS
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.SkippedInspectionDocument
import io.github.amichne.kast.protocol.contract.SkippedInspectionReason

/** Every selected file has one entry in [files], so no file is absent from the answer without a gap. */
class InspectedFiles
internal constructor(
    private val profile: InspectionProfileSelection,
    val files: List<FileInspection>,
) {
    /** The answer after [files] took the place of the inspected ones, such as after a write that failed. */
    fun report(files: List<FileInspection>, unimportedSourceRoots: List<ProtocolText>): InspectionRunResult {
        val inspected = files.filterIsInstance<FileInspection.Inspected>()
        val gaps = files.flatMap { file -> file.gapReasons().map { fileGap(file, it) } }
        return InspectionRunResult(
            profile = profile.name,
            inspectedFiles = inspected.size,
            inspectionsRun = profile.size,
            findings = admittedList(inspected.flatMap { it.findings }),
            gaps =
                InspectionGapsDocument(
                    inspections = admittedList((profile.skipped + failures(inspected)).take(MAX_PROTOCOL_ITEMS)),
                    files = admittedList(gaps.take(MAX_PROTOCOL_ITEMS)),
                    moreFiles = (gaps.size - MAX_PROTOCOL_ITEMS).coerceAtLeast(0),
                    unimportedSourceRoots = admittedList(unimportedSourceRoots.take(MAX_PROTOCOL_ITEMS)),
                ),
            inspectionsOutsideFiles = admittedList(profile.outsideFiles),
        )
    }

    private fun failures(inspected: List<FileInspection.Inspected>): List<SkippedInspectionDocument> =
        inspected
            .flatMap { it.failedRules }
            .distinct()
            .sorted()
            .map { SkippedInspectionDocument(admittedText(it), SkippedInspectionReason.FAILED) }
}

private fun FileInspection.gapReasons(): List<InspectionFileGapReason> =
    when (this) {
        is FileInspection.Inspected -> gaps.sorted()
        is FileInspection.NotInspected -> listOf(reason)
    }

private fun fileGap(file: FileInspection, reason: InspectionFileGapReason) =
    InspectionFileGapDocument(admittedText(file.path.toString()), reason)

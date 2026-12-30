package io.github.amichne.kast.diagnostic.intellij.inspection

import io.github.amichne.kast.protocol.contract.CleanupDocument
import io.github.amichne.kast.protocol.contract.InspectionFileGapReason
import io.github.amichne.kast.protocol.contract.InspectionFindingDocument
import io.github.amichne.kast.protocol.contract.InspectionProblemDocument
import java.nio.file.Path

/** What one request does with the edits that it computes. */
enum class InspectionPurpose {
    REPORT,
    CLEANUP,
}

/** The answer for one file. */
sealed interface FileInspection {
    val path: Path

    /** The inspections ran. [gaps] names what is still missing for this file. */
    class Inspected
    internal constructor(
        override val path: Path,
        val findings: List<InspectionFindingDocument>,
        val gaps: Set<InspectionFileGapReason>,
        val cleanup: FileCleanup,
        internal val failedRules: Set<String>,
    ) : FileInspection {
        /** The file kept its earlier text, so each of its problems remains. */
        fun notCleaned(reason: InspectionFileGapReason): Inspected =
            when (cleanup) {
                FileCleanup.None -> this
                is FileCleanup.Edited ->
                    Inspected(
                        path = path,
                        findings =
                            (findings +
                                    cleanup.applied.map {
                                        InspectionFindingDocument(it, CleanupDocument.FILE_NOT_CLEANED)
                                    })
                                .inFileOrder(),
                        gaps = gaps + reason,
                        cleanup = FileCleanup.None,
                        failedRules = failedRules,
                    )
            }
    }

    /** No inspection read the file. */
    class NotInspected internal constructor(override val path: Path, val reason: InspectionFileGapReason) :
        FileInspection
}

/** The text that the cleanup gives one file. */
sealed interface FileCleanup {
    data object None : FileCleanup

    /** [cleaned] is valid only while the file has exactly the bytes [inspected]. */
    class Edited
    internal constructor(
        val inspected: ByteArray,
        val cleaned: ByteArray,
        val applied: List<InspectionProblemDocument>,
    ) : FileCleanup
}

internal fun List<InspectionFindingDocument>.inFileOrder(): List<InspectionFindingDocument> =
    sortedWith(compareBy({ it.problem.site.start.value }, { it.problem.site.end.value }, { it.problem.rule.value }))

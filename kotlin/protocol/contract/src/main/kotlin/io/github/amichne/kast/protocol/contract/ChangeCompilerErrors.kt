package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.Serializable

enum class ChangeCompilerErrorFailure {
    INVALID_PATH,
    INVALID_LINE,
    INVALID_COLUMN,
    INVALID_CODE,
    INVALID_MESSAGE,
}

/** One-based UTF-16 column. */
@JvmInline
value class SourceColumnNumberDocument private constructor(val value: Long) {
    companion object {
        fun parse(raw: Long): Refinement<SourceColumnNumberDocument, ChangeCompilerErrorFailure> =
            if (raw in 1..Int.MAX_VALUE.toLong() + 1) Refinement.Refined(SourceColumnNumberDocument(raw))
            else Refinement.Rejected(ChangeCompilerErrorFailure.INVALID_COLUMN)
    }
}

/** One compiler error at its position in the source that contains the edit, before Kast restores the original. */
data class ChangeCompilerError(
    val path: ChangePreviewPath,
    val line: SourceLineNumberDocument,
    val column: SourceColumnNumberDocument,
    val code: ProtocolText,
    val message: ProtocolText,
)

enum class ChangeCompilerErrorsFailure {
    EMPTY,
    TOO_MANY_ENTRIES,
    TOTAL_BELOW_ENTRIES,
    INVALID_ENTRY,
}

/** The first errors in source order and the count of all errors. An empty set cannot explain a rejection. */
class ChangeCompilerErrors private constructor(entries: List<ChangeCompilerError>, val total: Int) {
    val entries: List<ChangeCompilerError> = entries.toList()

    override fun equals(other: Any?): Boolean =
        other is ChangeCompilerErrors && entries == other.entries && total == other.total

    override fun hashCode(): Int = 31 * entries.hashCode() + total

    override fun toString(): String = "ChangeCompilerErrors(entries=$entries, total=$total)"

    companion object {
        const val MAXIMUM_ENTRIES: Int = 20

        fun admit(
            entries: List<ChangeCompilerError>,
            total: Int,
        ): Refinement<ChangeCompilerErrors, ChangeCompilerErrorsFailure> =
            when {
                entries.isEmpty() -> Refinement.Rejected(ChangeCompilerErrorsFailure.EMPTY)
                entries.size > MAXIMUM_ENTRIES -> Refinement.Rejected(ChangeCompilerErrorsFailure.TOO_MANY_ENTRIES)
                total < entries.size -> Refinement.Rejected(ChangeCompilerErrorsFailure.TOTAL_BELOW_ENTRIES)
                else -> Refinement.Refined(ChangeCompilerErrors(entries, total))
            }

        fun admitDocuments(
            documents: List<ChangeCompilerErrorDocument>,
            total: Int,
        ): Refinement<ChangeCompilerErrors, ChangeCompilerErrorsFailure> {
            val entries = documents.map { document ->
                when (val admitted = document.admit()) {
                    is Refinement.Refined -> admitted.value
                    is Refinement.Rejected -> return Refinement.Rejected(ChangeCompilerErrorsFailure.INVALID_ENTRY)
                }
            }
            return admit(entries, total)
        }
    }
}

/** Serialized form of one [ChangeCompilerError]. */
@Serializable
data class ChangeCompilerErrorDocument(
    val path: String,
    val line: Long,
    val column: Long,
    val code: String,
    val message: String,
) {
    fun admit(): Refinement<ChangeCompilerError, ChangeCompilerErrorFailure> {
        val admittedPath =
            when (val parsed = ChangePreviewPath.parse(path)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return Refinement.Rejected(ChangeCompilerErrorFailure.INVALID_PATH)
            }
        val admittedLine =
            when (val parsed = SourceLineNumberDocument.parse(line)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return Refinement.Rejected(ChangeCompilerErrorFailure.INVALID_LINE)
            }
        val admittedColumn =
            when (val parsed = SourceColumnNumberDocument.parse(column)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return parsed
            }
        val admittedCode =
            when (val parsed = ProtocolText.parse(code)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return Refinement.Rejected(ChangeCompilerErrorFailure.INVALID_CODE)
            }
        val admittedMessage =
            when (val parsed = ProtocolText.parse(message)) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return Refinement.Rejected(ChangeCompilerErrorFailure.INVALID_MESSAGE)
            }
        return Refinement.Refined(
            ChangeCompilerError(admittedPath, admittedLine, admittedColumn, admittedCode, admittedMessage)
        )
    }

    companion object {
        fun from(error: ChangeCompilerError): ChangeCompilerErrorDocument =
            ChangeCompilerErrorDocument(
                error.path.value,
                error.line.value,
                error.column.value,
                error.code.value,
                error.message.value,
            )
    }
}

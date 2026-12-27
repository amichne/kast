package conventions

/** The size that a Kotlin file of one source set can have without a row in the baseline. */
enum class KotlinFileBudget(val sourceSet: String, val maximumLines: Int) {
    PRODUCTION(sourceSet = "main", maximumLines = 400),
    TEST(sourceSet = "test", maximumLines = 600);

    fun covers(relativePath: String): Boolean = "/src/$sourceSet/" in "/$relativePath"
}

/** Admitted, repository-relative allowances. The parser owns the checked-in TSV contract. */
class KotlinFileLengthBaseline private constructor(private val limits: Map<SourcePath, LineLimit>) {
    sealed interface Admission {
        data class Accepted(val baseline: KotlinFileLengthBaseline) : Admission

        data class Rejected(val reason: Failure, val line: Int) : Admission
    }

    enum class Failure {
        INVALID_ROW,
        INVALID_PATH,
        INVALID_LIMIT,
        DUPLICATE_PATH,
    }

    private data class SourcePath(val relative: String)

    private data class LineLimit(val count: Int)

    fun limitFor(relativePath: String, defaultLimit: Int): Int =
        maxOf(defaultLimit, limits[SourcePath(relativePath)]?.count ?: defaultLimit)

    /** The rows that permit more than their file needs. [lines] holds the size of each file that a budget covers. */
    fun staleRows(lines: Map<String, Int>): List<StaleRow> =
        limits.mapNotNull { (path, limit) ->
            val observed = lines[path.relative]
            val budget = KotlinFileBudget.entries.find { it.covers(path.relative) }
            when {
                observed == null || budget == null -> StaleRow.Unmatched(path.relative)
                observed <= budget.maximumLines -> StaleRow.WithinBudget(path.relative, observed, budget)
                observed < limit.count -> StaleRow.Loose(path.relative, limit.count, observed)
                else -> null
            }
        }

    sealed interface StaleRow {
        val path: String

        /** No covered file has this path. */
        data class Unmatched(override val path: String) : StaleRow

        /** The file obeys the budget of its source set, so it needs no row. */
        data class WithinBudget(override val path: String, val lines: Int, val budget: KotlinFileBudget) : StaleRow

        /** The file became shorter, and the row lets it grow again. */
        data class Loose(override val path: String, val recorded: Int, val lines: Int) : StaleRow
    }

    companion object {
        val EMPTY = KotlinFileLengthBaseline(emptyMap())

        fun parse(lines: List<String>): Admission {
            val limits = linkedMapOf<SourcePath, LineLimit>()
            for ((index, line) in lines.withIndex()) {
                if (line.isBlank() || line.startsWith("#")) continue
                val columns = line.split('\t')
                if (columns.size != 2) return Admission.Rejected(Failure.INVALID_ROW, index + 1)
                val (path, rawLimit) = columns
                if (
                    !path.endsWith(".kt") ||
                        path.any { it.isISOControl() || it == '\\' || it == ':' } ||
                        path.split('/').any { it.isEmpty() || it == "." || it == ".." }
                ) {
                    return Admission.Rejected(Failure.INVALID_PATH, index + 1)
                }
                val limit = rawLimit.toIntOrNull()
                if (limit == null || limit <= 0 || rawLimit != limit.toString()) {
                    return Admission.Rejected(Failure.INVALID_LIMIT, index + 1)
                }
                val sourcePath = SourcePath(path)
                if (sourcePath in limits) return Admission.Rejected(Failure.DUPLICATE_PATH, index + 1)
                limits[sourcePath] = LineLimit(limit)
            }
            return Admission.Accepted(KotlinFileLengthBaseline(limits.toMap()))
        }
    }
}

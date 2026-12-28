package conventions.closedflow

import conventions.syntax.validKotlinPath

data class ClosedFlowSource(val path: String, val content: String)

internal data class ClosedFlowKey(val path: String, val form: OpenFlow)

/** Recorded debt. A row permits an exact count, so each repair must lower or delete its row. */
internal class ClosedFlowBaseline private constructor(val allowed: Map<ClosedFlowKey, Int>) {
    sealed interface Admission {
        data class Accepted(val baseline: ClosedFlowBaseline) : Admission

        data class Rejected(val violation: ClosedFlowViolation.InvalidBaseline) : Admission
    }

    private sealed interface Row {
        data class Allowance(val key: ClosedFlowKey, val count: Int) : Row

        data class Rejected(val reason: ClosedFlowBaselineFailure) : Row
    }

    companion object {
        fun parse(text: String): Admission {
            val allowed = linkedMapOf<ClosedFlowKey, Int>()
            for ((index, line) in text.lines().withIndex()) {
                if (line.isBlank() || line.startsWith("#")) continue
                val reason =
                    when (val row = parseRow(line)) {
                        is Row.Rejected -> row.reason
                        is Row.Allowance ->
                            if (allowed.put(row.key, row.count) == null) continue
                            else ClosedFlowBaselineFailure.DUPLICATE_ROW
                    }
                return Admission.Rejected(ClosedFlowViolation.InvalidBaseline(index + 1, reason))
            }
            return Admission.Accepted(ClosedFlowBaseline(allowed.toMap()))
        }

        private fun parseRow(line: String): Row {
            val cells = line.split('\t')
            if (cells.size != 3) return Row.Rejected(ClosedFlowBaselineFailure.INVALID_ROW)
            val (path, name, count) = cells
            val form = OpenFlow.entries.find { it.name == name }
            return when {
                !validKotlinPath(path) -> Row.Rejected(ClosedFlowBaselineFailure.INVALID_PATH)
                form == null -> Row.Rejected(ClosedFlowBaselineFailure.UNKNOWN_FORM)
                !COUNT.matches(count) -> Row.Rejected(ClosedFlowBaselineFailure.INVALID_COUNT)
                else -> Row.Allowance(ClosedFlowKey(path, form), count.toInt())
            }
        }

        private val COUNT = Regex("[1-9][0-9]{0,3}")
    }
}

/** Compares the open forms in [verify]'s sources with the baseline. Neither a higher nor a lower count passes. */
class ClosedFlowGuard {
    fun verify(sources: List<ClosedFlowSource>, baseline: String): List<ClosedFlowViolation> =
        when (val admission = ClosedFlowBaseline.parse(baseline)) {
            is ClosedFlowBaseline.Admission.Rejected -> listOf(admission.violation)
            is ClosedFlowBaseline.Admission.Accepted -> compare(scan(sources), admission.baseline.allowed)
        }

    private fun scan(sources: List<ClosedFlowSource>): List<ClosedFlowScanner.Scan> =
        ClosedFlowScanner().use { scanner -> sources.sortedBy { it.path }.map { scanner.scan(it.path, it.content) } }

    private fun compare(
        scans: List<ClosedFlowScanner.Scan>,
        allowed: Map<ClosedFlowKey, Int>,
    ): List<ClosedFlowViolation> {
        val malformed = scans.filterIsInstance<ClosedFlowScanner.Scan.Rejected>().map { it.violation }
        val accepted = scans.filterIsInstance<ClosedFlowScanner.Scan.Accepted>()
        val claims = OutcomeFamilies(accepted.flatMap { it.states }).claims(accepted.flatMap { it.fallbacks })
        val observed = (accepted.flatMap { it.findings } + claims).groupBy { ClosedFlowKey(it.path, it.form) }
        val added =
            observed.mapNotNull { (key, found) ->
                val limit = allowed[key] ?: 0
                if (found.size > limit) ClosedFlowViolation.Added(key.form, limit, found) else null
            }
        val stale =
            allowed.mapNotNull { (key, limit) ->
                val count = observed[key]?.size ?: 0
                if (count < limit) ClosedFlowViolation.Stale(key.path, key.form, limit, count) else null
            }
        return malformed + added + stale
    }
}

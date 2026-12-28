package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryExecutionRejectionDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.query.contract.QueryBudget

private const val NANOSECONDS_PER_MILLISECOND = 1_000_000L

/** One budget for every read that an invocation starts: each key search, each sub-query and the question itself. */
internal class QueryInvocationMeter(val allowance: QueryBudget, private val nanoTime: () -> Long) {
    private val started = nanoTime()
    private var consumedWork = 0L

    fun consume(work: Long) {
        consumedWork = consumedWork.saturatedAdd(work)
    }

    /** What the reads so far left. A first read has the whole allowance and meters its own time. */
    fun remaining(): Refinement<QueryBudget, QueryRunRejection> {
        if (consumedWork == 0L) return Refinement.Refined(allowance)
        val elapsed = (nanoTime() - started).coerceAtLeast(0L) / NANOSECONDS_PER_MILLISECOND
        val resources = allowance.resources
        return when (val remaining = resources.remainingAfter(consumedWork, elapsed)) {
            is Refinement.Refined -> Refinement.Refined(allowance.copy(resources = remaining.value))
            is Refinement.Rejected ->
                Refinement.Rejected(
                    QueryRunRejection.ExecutionRejected(
                        if (resources.hasTimeRemaining(elapsed)) QueryExecutionRejectionDocument.INVOCATION_WORK_LIMIT
                        else QueryExecutionRejectionDocument.INVOCATION_TIME_LIMIT
                    )
                )
        }
    }
}

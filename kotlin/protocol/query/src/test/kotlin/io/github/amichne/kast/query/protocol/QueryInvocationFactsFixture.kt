package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryInvocationStop
import io.github.amichne.kast.query.contract.QueryByteLimit
import io.github.amichne.kast.query.contract.QueryStorageAllowance

/** Appends [page] under a positive byte [capacity]. */
internal fun QueryInvocationFacts.append(
    page: SymbolInvocationPage,
    capacity: Long,
): Refinement<Unit, QueryInvocationTransition.Stopped> =
    when (val limit = QueryByteLimit.parse(capacity)) {
        is Refinement.Refined -> append(page, QueryStorageAllowance.Bounded(limit.value))
        is Refinement.Rejected ->
            Refinement.Rejected(QueryInvocationTransition.Stopped(QueryInvocationStop.RETAINED_BYTES_LIMIT))
    }

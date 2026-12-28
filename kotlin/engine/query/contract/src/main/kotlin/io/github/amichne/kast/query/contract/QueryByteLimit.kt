package io.github.amichne.kast.query.contract

import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.Refinement

enum class QueryByteLimitFailure {
    NOT_POSITIVE
}

@JvmInline
value class QueryByteLimit private constructor(val value: Long) {
    companion object {
        val DefaultCheckpoint = QueryByteLimit(ReadLimitParameter.QUERY_CHECKPOINT_BYTES.defaultValue.toLong())

        fun parse(raw: Long): Refinement<QueryByteLimit, QueryByteLimitFailure> =
            if (raw > 0L) {
                Refinement.Refined(QueryByteLimit(raw))
            } else {
                Refinement.Rejected(QueryByteLimitFailure.NOT_POSITIVE)
            }
    }
}

package io.github.amichne.kast.coordinator

import io.github.amichne.kast.kernel.ElapsedTimeLimitMillis
import io.github.amichne.kast.kernel.Refinement

internal fun coordinatorDeadline(value: Long): ElapsedTimeLimitMillis =
    when (val admitted = ElapsedTimeLimitMillis.parse(value)) {
        is Refinement.Refined -> admitted.value
        is Refinement.Rejected -> error("Invalid fixed coordinator deadline")
    }

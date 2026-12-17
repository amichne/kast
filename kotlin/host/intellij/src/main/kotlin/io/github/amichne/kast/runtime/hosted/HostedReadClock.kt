package io.github.amichne.kast.runtime.hosted

import io.github.amichne.kast.query.service.QueryNanoClock
import io.github.amichne.kast.traversal.service.TraversalNanoClock

/** One monotonic time source for the deadline and the services charged against it. */
internal object HostedReadClock : QueryNanoClock, TraversalNanoClock {
    override fun now(): Long = System.nanoTime()
}

package io.github.amichne.kast.coordinator.ide

import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Each lifecycle frame owns its deadline. Cancelling one cannot cancel another frame or the native operation. */
internal fun interface LifecycleExchangeTimer {
    fun schedule(expire: () -> Unit): AutoCloseable

    data object Native : LifecycleExchangeTimer {
        // Preparation polls inspection and status for the duration of a Gradle import. Keep only live deadlines.
        private val timer =
            ScheduledThreadPoolExecutor(
                    1,
                    Thread.ofPlatform()
                        .daemon()
                        .inheritInheritableThreadLocals(false)
                        .name("kast-lifecycle-deadlines")
                        .factory(),
                )
                .apply { removeOnCancelPolicy = true }

        override fun schedule(expire: () -> Unit): AutoCloseable {
            val future = timer.schedule(expire, LIMIT_MILLIS, TimeUnit.MILLISECONDS)
            return AutoCloseable { future.cancel(false) }
        }
    }

    companion object {
        const val LIMIT_MILLIS = 5_000L
    }
}

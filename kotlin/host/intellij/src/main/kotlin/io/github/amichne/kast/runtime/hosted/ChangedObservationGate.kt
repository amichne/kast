package io.github.amichne.kast.runtime.hosted

/**
 * Admits a polled observation to the Host log only when it differs from the last admitted one.
 *
 * Coordinators poll lifecycle state every 100 ms, so an unchanged state would otherwise write ten records a second.
 * Repeats are counted, and the next changed record carries that count, so the log keeps every transition and a bounded
 * measure of how long each state held.
 */
internal class ChangedObservationGate<Key : Any> {
    private var last: Key? = null
    private var repeats = 0L

    /** Null when [key] repeats the last admitted observation; otherwise the number of repeats that it ends. */
    @Synchronized
    fun admit(key: Key): Long? {
        if (key == last) {
            repeats++
            return null
        }
        val ended = repeats
        last = key
        repeats = 0
        return ended
    }
}

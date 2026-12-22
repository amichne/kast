package io.github.amichne.kast.workspace.intellij.read.hosted

import kotlinx.coroutines.delay
import kotlinx.serialization.Serializable

/** One admitted read that still holds its reader. [readId] matches a rejected read's `detail.holders`. */
@Serializable
internal data class HostedReaderHold(
    val readId: String,
    val stage: HostedQueryStage,
    val heldMillis: Long,
    val waitingReads: Int,
)

/** Reports after ten seconds, then each time the hold doubles, so an unbounded read stays bounded in the log. */
internal suspend fun reportReaderHold(publish: (heldMillis: Long) -> Unit) {
    var held = READER_HOLD_FIRST_REPORT_MILLIS
    delay(held)
    while (true) {
        publish(held)
        delay(held)
        held *= 2
    }
}

private const val READER_HOLD_FIRST_REPORT_MILLIS = 10_000L

package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.RUNTIME_CONTENT_TIME_SECONDS
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.attribute.FileTime
import java.util.concurrent.TimeUnit
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

internal val CONTENT_TIME: FileTime = FileTime.from(RUNTIME_CONTENT_TIME_SECONDS.toLong(), TimeUnit.SECONDS)

/**
 * Gives each runtime file that an index can hold the fixed time, before the first Host of a workspace starts on it. The
 * installer that wrote the runtime can be older than this rule: it is a published program with its own release.
 *
 * Only the times change. An executable keeps its time, because process admission compares it. The runtime's own records
 * are not in its manifest and stay as installed, because product admission binds their change time. Without the fixed
 * times each answer is still correct, so [RuntimeContentTimes.UNAVAILABLE] is reported and stops nothing.
 */
@IgnorableReturnValue
internal fun AdmittedContainerRuntime.settleContentTimes(): RuntimeContentTimes {
    val indexed = manifest.files.filterIsInstance<RuntimeArchiveEntry.File>().filter { !it.executable }
    val settled = containerFiles {
        val stale =
            indexed
                .map { root.resolve(it.path) }
                .filter { Files.getLastModifiedTime(it, NOFOLLOW_LINKS) != CONTENT_TIME }
        for (file in stale) Files.setLastModifiedTime(file, CONTENT_TIME)
        Refinement.Refined(if (stale.isEmpty()) RuntimeContentTimes.CURRENT else RuntimeContentTimes.FIXED)
    }
    val outcome =
        when (settled) {
            is Refinement.Rejected -> RuntimeContentTimes.UNAVAILABLE
            is Refinement.Refined -> settled.value
        }
    System.err.println(containerJson.encodeToString(RuntimeContentTimesProgress(outcome)))
    return outcome
}

@Serializable
internal enum class RuntimeContentTimes {
    CURRENT,
    FIXED,
    UNAVAILABLE,
}

@Serializable
private data class RuntimeContentTimesProgress(
    val result: RuntimeContentTimes,
    @Required val event: String = "kast_runtime_content_times",
)

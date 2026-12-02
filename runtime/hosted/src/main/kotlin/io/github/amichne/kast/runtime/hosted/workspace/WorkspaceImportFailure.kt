package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.externalSystem.model.LocationAwareExternalSystemException
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemPartialResolutionException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import kotlinx.serialization.Serializable

/**
 * Why IntelliJ rejected a Gradle import, as the Host log keeps it. The public failure stays `IMPORT_FAILED`; this
 * record tells a reader whether the build script, the IDE's model builders or an empty model stopped it.
 */
@Serializable
internal data class WorkspaceImportFailureObservation(
    val cause: WorkspaceImportFailureCause,
    /** The build file and line Gradle named, relative to the workspace root; absent for a file outside it. */
    val location: WorkspaceImportFailureLocation? = null,
    /** Error messages the sync reported. Only the first is kept, bounded and without URL credentials. */
    val syncErrors: Int,
    val firstSyncError: String? = null,
)

@Serializable
internal enum class WorkspaceImportFailureCause {
    /** Gradle failed while it evaluated the build, for example on a plugin it could not resolve. */
    BUILD_FAILED,
    /** Gradle finished, but IntelliJ recorded sync errors and kept only part of the model. */
    PARTIAL_MODEL,
    /** The import finished without an error and without any module. */
    NO_MODULE,
    /** The import ended with another exception. */
    IMPORT_EXCEPTION,
}

@Serializable internal data class WorkspaceImportFailureLocation(val file: String, val line: Int)

/** The bounded sync messages of one import. Messages after [LIMIT] are counted, not kept. */
internal class WorkspaceImportSyncErrors {
    private var count = 0
    private var first: String? = null

    @Synchronized
    fun record(message: String) {
        count++
        if (first == null) first = boundedSyncMessage(message)
    }

    @Synchronized fun snapshot(): Pair<Int, String?> = count to first

    companion object {
        const val LIMIT = 240
    }
}

internal fun importFailureObservation(
    failure: Throwable?,
    root: Path,
    syncErrors: WorkspaceImportSyncErrors,
): WorkspaceImportFailureObservation {
    val (count, first) = syncErrors.snapshot()
    val chain = generateSequence(failure) { it.cause }.take(MAXIMUM_CAUSES).toList()
    val located = chain.firstNotNullOfOrNull { it as? LocationAwareExternalSystemException }
    val cause =
        when {
            failure == null -> WorkspaceImportFailureCause.NO_MODULE
            chain.any { it is ExternalSystemPartialResolutionException } -> WorkspaceImportFailureCause.PARTIAL_MODEL
            located != null -> WorkspaceImportFailureCause.BUILD_FAILED
            else -> WorkspaceImportFailureCause.IMPORT_EXCEPTION
        }
    return WorkspaceImportFailureObservation(cause, located?.let { location(it, root) }, count, first)
}

private fun location(failure: LocationAwareExternalSystemException, root: Path): WorkspaceImportFailureLocation? {
    val line = failure.line ?: return null
    val file =
        try {
            Path.of(failure.filePath).normalize()
        } catch (_: InvalidPathException) {
            return null
        }
    return if (file.isAbsolute && file.startsWith(root) && line > 0)
        WorkspaceImportFailureLocation(root.relativize(file).toString(), line)
    else null
}

/** One line, at most [WorkspaceImportSyncErrors.LIMIT] characters, with any `user:password@` removed from URLs. */
internal fun boundedSyncMessage(message: String): String =
    message
        .lineSequence()
        .map(String::trim)
        .firstOrNull(String::isNotEmpty)
        .orEmpty()
        .replace(URL_CREDENTIALS, "://")
        .take(WorkspaceImportSyncErrors.LIMIT)

private val URL_CREDENTIALS = Regex("://[^/@\\s]+@")
private const val MAXIMUM_CAUSES = 16

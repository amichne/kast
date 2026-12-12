package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.externalSystem.model.ExternalSystemException
import com.intellij.openapi.externalSystem.model.LocationAwareExternalSystemException
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemPartialResolutionException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.InvalidPathException
import java.nio.file.Path
import javax.net.ssl.SSLException
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLKeyException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLProtocolException
import kotlinx.serialization.Serializable

/**
 * Why IntelliJ rejected a Gradle import, as the Host log keeps it. The public failure stays `IMPORT_FAILED`; this
 * record tells a reader whether the build script, the IDE's model builders, the network or an empty model stopped it.
 */
@Serializable
internal data class WorkspaceImportFailureObservation(
    val cause: WorkspaceImportFailureCause,
    /** The build file and line Gradle named, relative to the workspace root; absent for a file outside it. */
    val location: WorkspaceImportFailureLocation? = null,
    /** Error messages the sync reported. Only the first is kept, bounded and without URL credentials. */
    val syncErrors: Int,
    val firstSyncError: String? = null,
    /** The innermost exception's class and first message line, bounded and without URL credentials. */
    val rootFailure: String? = null,
)

@Serializable
internal enum class WorkspaceImportFailureCause {
    /** Gradle failed while it evaluated the build, for example on a plugin it could not resolve. */
    BUILD_FAILED,
    /** Gradle finished, but IntelliJ recorded sync errors and kept only part of the model. */
    PARTIAL_MODEL,
    /**
     * The import finished without an error and without the root build's module. A root build script that does not
     * compile ends this way while its included builds keep their modules.
     */
    ROOT_MODULE_MISSING,
    /**
     * A connection failed before Gradle had what it needed, such as its own distribution through the wrapper or a
     * dependency: the host was unknown, refused the connection or did not answer.
     */
    NETWORK_UNREACHABLE,
    /** A TLS handshake failed, for example when a proxy's certificate is not in the trust store Gradle uses. */
    TLS_REJECTED,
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
    val reported = chain.flatMap(::reportedFailures)
    val cause =
        when {
            failure == null -> WorkspaceImportFailureCause.ROOT_MODULE_MISSING
            chain.any { it is ExternalSystemPartialResolutionException } -> WorkspaceImportFailureCause.PARTIAL_MODEL
            located != null -> WorkspaceImportFailureCause.BUILD_FAILED
            reported.any { it.isOneOf(TLS_FAILURES) } -> WorkspaceImportFailureCause.TLS_REJECTED
            reported.any { it.isOneOf(UNREACHABLE_FAILURES) } -> WorkspaceImportFailureCause.NETWORK_UNREACHABLE
            else -> WorkspaceImportFailureCause.IMPORT_EXCEPTION
        }
    return WorkspaceImportFailureObservation(
        cause,
        located?.let { location(it, root) },
        count,
        first,
        reported.lastOrNull()?.let { boundedSyncMessage(it.line) },
    )
}

/** One exception as IntelliJ reported it: its class and the names of its supertypes, and its first line. */
private class ReportedFailure(val classNames: List<String>, val line: String) {
    fun isOneOf(names: Set<String>): Boolean = classNames.any(names::contains)
}

/**
 * A live exception reports its own class hierarchy. An [ExternalSystemException] does not chain its cause: it keeps the
 * cause's printed stack trace, so its first line and each `Caused by:` line report a class by name alone.
 */
private fun reportedFailures(failure: Throwable): List<ReportedFailure> {
    val name = failure.javaClass.name
    val live =
        ReportedFailure(
            generateSequence<Class<*>>(failure.javaClass) { it.superclass }.map(Class<*>::getName).toList(),
            failure.message?.takeIf(String::isNotBlank)?.let { "$name: $it" } ?: name,
        )
    val recorded =
        (failure as? ExternalSystemException)
            ?.originalReason
            .orEmpty()
            .lineSequence()
            .withIndex()
            .mapNotNull { (index, line) ->
                when {
                    index == 0 -> line
                    line.startsWith(CAUSED_BY) -> line.removePrefix(CAUSED_BY)
                    else -> null
                }
            }
            .map(String::trim)
            .filter(String::isNotEmpty)
            .take(MAXIMUM_CAUSES)
            .map { ReportedFailure(listOf(it.substringBefore(':').trim()), it) }
            .toList()
    return listOf(live) + recorded
}

private const val CAUSED_BY = "Caused by: "

/** Recorded causes carry no hierarchy, so the TLS subclasses are named as well as their supertype. */
private val TLS_FAILURES =
    setOf(
        SSLException::class.java.name,
        SSLHandshakeException::class.java.name,
        SSLPeerUnverifiedException::class.java.name,
        SSLProtocolException::class.java.name,
        SSLKeyException::class.java.name,
    )

private val UNREACHABLE_FAILURES =
    setOf(
        ConnectException::class.java.name,
        NoRouteToHostException::class.java.name,
        UnknownHostException::class.java.name,
        SocketTimeoutException::class.java.name,
    )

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

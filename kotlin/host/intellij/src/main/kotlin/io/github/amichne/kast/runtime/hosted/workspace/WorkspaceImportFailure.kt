package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.externalSystem.model.ExternalSystemException
import com.intellij.openapi.externalSystem.model.LocationAwareExternalSystemException
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemPartialResolutionException
import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.GradleImportFailureLocation
import io.github.amichne.kast.protocol.contract.GradleImportRejection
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
 * Why IntelliJ rejected a Gradle import, as the Host log keeps it. [rejection] is the part that explains a public
 * `IMPORT_FAILED`.
 */
@Serializable
internal data class WorkspaceImportFailureObservation(
    val cause: GradleImportFailureCause,
    /** The build file and line Gradle named, relative to the workspace root; absent for a file outside it. */
    val location: GradleImportFailureLocation? = null,
    /** Error messages the sync reported. Only the first is kept, bounded and without URL credentials. */
    val syncErrors: Int,
    val firstSyncError: String? = null,
    /** The innermost exception's class and first line, or the failure Gradle printed; bounded, no URL credentials. */
    val rootFailure: String? = null,
) {
    /** A partial or missing model has its reason in a sync error; every other cause has it in the exception. */
    fun rejection(log: Path): GradleImportRejection =
        GradleImportRejection(
            cause = cause,
            log = log.toString(),
            location = location,
            message =
                when (cause) {
                    GradleImportFailureCause.PARTIAL_MODEL,
                    GradleImportFailureCause.ROOT_MODULE_MISSING -> firstSyncError ?: rootFailure
                    GradleImportFailureCause.BUILD_FAILED,
                    GradleImportFailureCause.NETWORK_UNREACHABLE,
                    GradleImportFailureCause.TLS_REJECTED,
                    GradleImportFailureCause.SOURCE_MODEL_REJECTED,
                    GradleImportFailureCause.IMPORT_EXCEPTION -> rootFailure ?: firstSyncError
                },
        )
}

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
    printed: GradlePrintedFailure? = null,
): WorkspaceImportFailureObservation {
    val (count, first) = syncErrors.snapshot()
    // A build that stops during configuration can end without an exception. Gradle's own report then names the cause.
    if (failure == null && printed != null)
        return WorkspaceImportFailureObservation(
            GradleImportFailureCause.BUILD_FAILED,
            printed.site?.let { location(it.file, it.line, root) },
            count,
            first,
            printed.message,
        )
    val chain = generateSequence(failure) { it.cause }.take(MAXIMUM_CAUSES).toList()
    val located = chain.firstNotNullOfOrNull { it as? LocationAwareExternalSystemException }
    val reported = chain.flatMap(::reportedFailures)
    val cause =
        when {
            failure == null -> GradleImportFailureCause.ROOT_MODULE_MISSING
            chain.any { it is ExternalSystemPartialResolutionException } -> GradleImportFailureCause.PARTIAL_MODEL
            located != null -> GradleImportFailureCause.BUILD_FAILED
            reported.any { it.isOneOf(TLS_FAILURES) } -> GradleImportFailureCause.TLS_REJECTED
            reported.any { it.isOneOf(UNREACHABLE_FAILURES) } -> GradleImportFailureCause.NETWORK_UNREACHABLE
            // Gradle's own API exception rejects the build even when it names no file, as for a missing directory.
            reported.any(ReportedFailure::isGradleBuildFailure) -> GradleImportFailureCause.BUILD_FAILED
            else -> GradleImportFailureCause.IMPORT_EXCEPTION
        }
    return WorkspaceImportFailureObservation(
        cause,
        located?.let { location(it.filePath, it.line, root) },
        count,
        first,
        reported.lastOrNull()?.let { boundedSyncMessage(it.line) },
    )
}

/** One exception as IntelliJ reported it: its class and the names of its supertypes, and its first line. */
private class ReportedFailure(val classNames: List<String>, val line: String) {
    fun isOneOf(names: Set<String>): Boolean = classNames.any(names::contains)

    fun isGradleBuildFailure(): Boolean = classNames.any { it.startsWith(GRADLE_API) }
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
private const val GRADLE_API = "org.gradle.api."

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

private fun location(path: String, line: Int?, root: Path): GradleImportFailureLocation? {
    if (line == null) return null
    val file =
        try {
            Path.of(path).normalize()
        } catch (_: InvalidPathException) {
            return null
        }
    return if (file.isAbsolute && file.startsWith(root) && line > 0)
        GradleImportFailureLocation(root.relativize(file).toString(), line)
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

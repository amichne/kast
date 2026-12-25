package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable

/**
 * Why IntelliJ rejected a Gradle import. [message] is one bounded line without URL credentials, and [log] is the
 * absolute path of the Host log that holds the full failure.
 */
@Serializable
data class GradleImportRejection(
    val cause: GradleImportFailureCause,
    val log: String,
    /** The build file and line that Gradle named; absent when Gradle named none inside the workspace. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val location: GradleImportFailureLocation? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val message: String? = null,
)

/** One line of a build file, with [file] relative to the workspace root. */
@Serializable data class GradleImportFailureLocation(val file: String, val line: Int)

@Serializable
enum class GradleImportFailureCause {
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
    /** The import finished, but Kast cannot match an IntelliJ module or source folder with the Gradle model. */
    SOURCE_MODEL_REJECTED,
    /** The import ended with another exception. */
    IMPORT_EXCEPTION,
}

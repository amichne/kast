package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ExternalSystemException
import com.intellij.openapi.externalSystem.model.LocationAwareExternalSystemException
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemPartialResolutionException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.file.Path
import java.util.concurrent.CompletionException
import javax.net.ssl.SSLHandshakeException
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class WorkspaceImportFailureTest {
    private val root = Path.of("/workspace/coroutines")

    @Test
    fun `a build script failure names its file and line below the root`() {
        val failure =
            LocationAwareExternalSystemException("Plugin was not found", "$root/benchmarks/build.gradle.kts", 6)
        assertEquals(
            WorkspaceImportFailureObservation(
                WorkspaceImportFailureCause.BUILD_FAILED,
                WorkspaceImportFailureLocation("benchmarks/build.gradle.kts", 6),
                syncErrors = 0,
                rootFailure =
                    "com.intellij.openapi.externalSystem.model.LocationAwareExternalSystemException: " +
                        "Plugin was not found",
            ),
            importFailureObservation(CompletionException(failure), root, WorkspaceImportSyncErrors()),
        )
    }

    @Test
    fun `a location outside the root or without a line is not recorded`() {
        for (failure in
            listOf(
                LocationAwareExternalSystemException("init script", "/elsewhere/init.gradle", 3),
                LocationAwareExternalSystemException("traversal", "$root/../other/build.gradle.kts", 3),
                LocationAwareExternalSystemException("no line", "$root/build.gradle.kts"),
            )) {
            val observation = importFailureObservation(failure, root, WorkspaceImportSyncErrors())
            assertEquals(WorkspaceImportFailureCause.BUILD_FAILED, observation.cause)
            assertEquals(null, observation.location, failure.message)
        }
    }

    @Test
    fun `a partial model keeps the count and the first bounded sync error`() {
        val errors = WorkspaceImportSyncErrors()
        errors.record("No matching toolchains found for requested specification: {languageVersion=11}.\nDetails")
        errors.record("second")
        val partial =
            ExternalSystemPartialResolutionException(
                DataNode(
                    ProjectKeys.PROJECT,
                    ProjectData(IntellijWorkspaceRefreshPort.GRADLE, "fixture", "$root", "$root"),
                    null,
                )
            )
        val observation = importFailureObservation(partial, root, errors)
        assertEquals(
            WorkspaceImportFailureObservation(
                WorkspaceImportFailureCause.PARTIAL_MODEL,
                syncErrors = 2,
                firstSyncError = "No matching toolchains found for requested specification: {languageVersion=11}.",
                // Its message is empty, so the class alone names it.
                rootFailure = ExternalSystemPartialResolutionException::class.java.name,
            ),
            observation,
        )
        // An absent location is omitted from the Host log line, not written as null.
        assertEquals(
            setOf("cause", "syncErrors", "firstSyncError", "rootFailure"),
            Json.parseToJsonElement(Json.encodeToString(observation)).jsonObject.keys,
        )
    }

    @Test
    fun `a model without its root build and another exception stay distinct`() {
        assertEquals(
            WorkspaceImportFailureCause.ROOT_MODULE_MISSING,
            importFailureObservation(null, root, WorkspaceImportSyncErrors()).cause,
        )
        assertEquals(
            WorkspaceImportFailureCause.IMPORT_EXCEPTION,
            importFailureObservation(ExternalSystemException("daemon"), root, WorkspaceImportSyncErrors()).cause,
        )
    }

    @Test
    fun `a refused wrapper download names the network and keeps the innermost exception`() {
        // The chain IntelliJ reported when the Gradle wrapper could not reach its distribution host.
        val refused = ConnectException("Connection refused (connect failed)")
        val failure = ExternalSystemException("Connection refused (connect failed)", refused)
        assertEquals(
            WorkspaceImportFailureObservation(
                WorkspaceImportFailureCause.NETWORK_UNREACHABLE,
                syncErrors = 0,
                rootFailure = "java.net.ConnectException: Connection refused (connect failed)",
            ),
            importFailureObservation(CompletionException(failure), root, WorkspaceImportSyncErrors()),
        )
        for (unreachable in
            listOf(
                UnknownHostException("services.gradle.org"),
                NoRouteToHostException("No route to host"),
                SocketTimeoutException("Connect timed out"),
            )) {
            assertEquals(
                WorkspaceImportFailureCause.NETWORK_UNREACHABLE,
                importFailureObservation(
                        ExternalSystemException("sync", unreachable),
                        root,
                        WorkspaceImportSyncErrors(),
                    )
                    .cause,
                unreachable.javaClass.name,
            )
        }
    }

    @Test
    fun `a rejected certificate is distinct from an unreachable host`() {
        // ExternalSystemException keeps its cause as text, so the handshake is found on a recorded `Caused by:` line.
        val download = IOException("Could not download", SSLHandshakeException("PKIX path building failed"))
        val observation =
            importFailureObservation(ExternalSystemException("sync", download), root, WorkspaceImportSyncErrors())
        assertEquals(WorkspaceImportFailureCause.TLS_REJECTED, observation.cause)
        assertEquals("javax.net.ssl.SSLHandshakeException: PKIX path building failed", observation.rootFailure)
        // A live chain reports the class hierarchy, so an SSLException subclass needs no name of its own.
        assertEquals(
            WorkspaceImportFailureCause.TLS_REJECTED,
            importFailureObservation(IOException("sync", NarrowTlsFailure()), root, WorkspaceImportSyncErrors()).cause,
        )
    }

    @Test
    fun `a located build failure keeps its location when the network caused it`() {
        val failure = LocationAwareExternalSystemException("Plugin was not found", "$root/build.gradle.kts", 2)
        failure.initCause(UnknownHostException("plugins.gradle.org"))
        val observation = importFailureObservation(failure, root, WorkspaceImportSyncErrors())
        assertEquals(WorkspaceImportFailureCause.BUILD_FAILED, observation.cause)
        assertEquals(WorkspaceImportFailureLocation("build.gradle.kts", 2), observation.location)
        assertEquals("java.net.UnknownHostException: plugins.gradle.org", observation.rootFailure)
    }

    @Test
    fun `a root failure without a message keeps its class and drops URL credentials`() {
        assertEquals(
            "java.lang.IllegalStateException",
            importFailureObservation(IllegalStateException(), root, WorkspaceImportSyncErrors()).rootFailure,
        )
        assertEquals(
            "java.net.UnknownHostException: https://repo.example/maven",
            importFailureObservation(
                    UnknownHostException("https://user:token@repo.example/maven\nsecond"),
                    root,
                    WorkspaceImportSyncErrors(),
                )
                .rootFailure,
        )
    }

    @Test
    fun `a kept sync error has no URL credentials and a fixed length`() {
        assertEquals(
            "Could not GET https://repo.example/maven/a.pom",
            boundedSyncMessage("  \nCould not GET https://user:token@repo.example/maven/a.pom\nsecond line"),
        )
        assertEquals(WorkspaceImportSyncErrors.LIMIT, boundedSyncMessage("x".repeat(1_000)).length)
    }

    private class NarrowTlsFailure : SSLHandshakeException("narrow")
}

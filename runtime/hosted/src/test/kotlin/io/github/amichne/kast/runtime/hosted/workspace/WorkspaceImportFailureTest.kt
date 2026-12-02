package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ExternalSystemException
import com.intellij.openapi.externalSystem.model.LocationAwareExternalSystemException
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.service.internal.ExternalSystemPartialResolutionException
import java.nio.file.Path
import java.util.concurrent.CompletionException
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
            ),
            observation,
        )
        // An absent location is omitted from the Host log line, not written as null.
        assertEquals(
            setOf("cause", "syncErrors", "firstSyncError"),
            Json.parseToJsonElement(Json.encodeToString(observation)).jsonObject.keys,
        )
    }

    @Test
    fun `an empty model and another exception stay distinct`() {
        assertEquals(
            WorkspaceImportFailureCause.NO_MODULE,
            importFailureObservation(null, root, WorkspaceImportSyncErrors()).cause,
        )
        assertEquals(
            WorkspaceImportFailureCause.IMPORT_EXCEPTION,
            importFailureObservation(ExternalSystemException("daemon"), root, WorkspaceImportSyncErrors()).cause,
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
}

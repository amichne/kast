package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.GradleImportRejection
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshFailure
import io.github.amichne.kast.protocol.contract.WorkspaceRefreshResult
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LifecycleImportFailureTest {
    private val rejection =
        GradleImportRejection(GradleImportFailureCause.BUILD_FAILED, "/state/log/idea.log", message = "no directory")

    @Test
    fun `the lifecycle reply keeps the reason of the failed import`() = runTest {
        val operation = (NativeWorkspacePreparation.admit("import", 1000, { 0 }) as Refinement.Refined).value
        val result =
            awaitLifecycleRefresh(
                IdeProjectTarget("host", "project", "/workspace"),
                operation,
                WorkspaceRefreshResult.Failed(
                    "import",
                    WorkspaceRefreshFailure.EFFECT_FAILED,
                    gradleImport = rejection,
                ),
                { error("unexpected status poll") },
                {},
            )
        assertEquals(IdeLifecycleResult.Blocked(IdeLifecycleFailure.IMPORT_FAILED, gradleImport = rejection), result)
    }
}

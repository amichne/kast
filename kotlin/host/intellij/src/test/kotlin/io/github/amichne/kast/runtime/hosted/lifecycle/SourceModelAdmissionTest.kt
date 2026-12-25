package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.workspace.intellij.read.NamedGradleSourceScopeFailure
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A workspace that each query would reject must not be ready. */
class SourceModelAdmissionTest {
    private val target = IdeProjectTarget("host", "project", "/workspace")
    private val log = Path.of("/state/log/idea.log")

    @Test
    fun `a model that no query can read blocks preparation and names the reason`() {
        val result = admit(NamedGradleSourceScopeFailure.OWNER_UNAVAILABLE) as IdeLifecycleResult.Blocked

        assertEquals(IdeLifecycleFailure.IMPORT_FAILED, result.reason)
        assertEquals(GradleImportFailureCause.SOURCE_MODEL_REJECTED, result.gradleImport?.cause)
        assertEquals("a source folder has no Gradle project", result.gradleImport?.message)
        assertEquals("/state/log/idea.log", result.gradleImport?.log)
    }

    @Test
    fun `a readable model is ready, and a query waits for indexing itself`() {
        val ready = IdeLifecycleResult.Opened(target)

        assertEquals(ready, sourceModelResult(Refinement.Refined(Unit), target, log))
        assertEquals(ready, admit(NamedGradleSourceScopeFailure.INDEXING))
        assertEquals(
            IdeLifecycleResult.Blocked(IdeLifecycleFailure.DISPOSED),
            admit(NamedGradleSourceScopeFailure.PROJECT_UNAVAILABLE),
        )
    }

    private fun admit(failure: NamedGradleSourceScopeFailure): IdeLifecycleResult =
        sourceModelResult(Refinement.Rejected(failure), target, log)
}

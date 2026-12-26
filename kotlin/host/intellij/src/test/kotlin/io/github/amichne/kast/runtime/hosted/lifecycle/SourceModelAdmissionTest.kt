package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.GradleImportFailureCause
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.IdeLifecycleResult
import io.github.amichne.kast.protocol.contract.IdeProjectTarget
import io.github.amichne.kast.workspace.intellij.read.BoundedModuleName
import io.github.amichne.kast.workspace.intellij.read.BoundedSourceRootIdentity
import io.github.amichne.kast.workspace.intellij.read.IdeRootMappingFailure
import io.github.amichne.kast.workspace.intellij.read.IdeSourceRootEvidence
import io.github.amichne.kast.workspace.intellij.read.NamedGradleSourceScopeFailure
import java.nio.file.Path
import kotlinx.coroutines.runBlocking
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

    @Test
    fun `a source root that IntelliJ has not loaded is refreshed before the model is judged`() {
        val steps = mutableListOf<String>()
        val absent = Refinement.Rejected(unavailableFolder())
        val captures = ArrayDeque(listOf(absent, Refinement.Refined(Unit)))

        val result = settled(steps) { captures.removeFirst() }

        assertEquals(IdeLifecycleResult.Opened(target), result)
        assertEquals(listOf("settle", "capture", "refresh", "settle", "capture"), steps)
    }

    @Test
    fun `a source root that stays unavailable after the refresh blocks preparation`() {
        val steps = mutableListOf<String>()

        val result = settled(steps) { Refinement.Rejected(unavailableFolder()) } as IdeLifecycleResult.Blocked

        assertEquals(GradleImportFailureCause.SOURCE_MODEL_REJECTED, result.gradleImport?.cause)
        assertEquals(listOf("settle", "capture", "refresh", "settle", "capture"), steps)
    }

    @Test
    fun `another failure of the model needs no refresh`() {
        val steps = mutableListOf<String>()

        val _ = settled(steps) { Refinement.Rejected(NamedGradleSourceScopeFailure.OWNER_UNAVAILABLE) }

        assertEquals(listOf("settle", "capture"), steps)
    }

    private fun settled(
        steps: MutableList<String>,
        capture: () -> Refinement<*, NamedGradleSourceScopeFailure>,
    ): IdeLifecycleResult = runBlocking {
        admitSourceModel(
            target = target,
            log = log,
            settle = {
                steps += "settle"
                IdeLifecycleResult.Opened(target)
            },
            capture = {
                steps += "capture"
                capture()
            },
            refreshSourceRoots = { steps += "refresh" },
        )
    }

    private fun unavailableFolder() =
        NamedGradleSourceScopeFailure.RootMapping(
            IdeRootMappingFailure.SourceFolderUnavailable(
                IdeSourceRootEvidence(
                    BoundedModuleName.observe("app.main"),
                    BoundedSourceRootIdentity.observe("file:///workspace/src/main/java"),
                )
            )
        )

    private fun admit(failure: NamedGradleSourceScopeFailure): IdeLifecycleResult =
        sourceModelResult(Refinement.Rejected(failure), target, log)
}

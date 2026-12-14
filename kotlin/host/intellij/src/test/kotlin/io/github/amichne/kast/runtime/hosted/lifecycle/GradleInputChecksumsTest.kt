package io.github.amichne.kast.runtime.hosted.lifecycle

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test

class GradleInputChecksumsTest {
    private val root =
        when (val admitted = CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/work/project"))) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> error("fixture root rejected: ${admitted.failure}")
        }

    private val settings = "/work/project/settings.gradle.kts"
    private val build = "/work/project/build.gradle.kts"
    private val userHomeProperties = "/home/gradle/gradle.properties"

    /** Each effect may run at most once and records exactly what production asked of it. */
    private class ScriptedEffects(
        private val refresh: ExternalGradleInputRefresh?,
        private val read: Map<String, Long>?,
        private val readAllowed: Boolean = true,
    ) {
        val refreshed = mutableListOf<List<String>>()
        val readPaths = mutableListOf<List<String>>()

        suspend fun refreshExternal(paths: List<String>): ExternalGradleInputRefresh {
            if (refreshed.isNotEmpty()) fail<Unit>("an exact refresh ran twice")
            refreshed += paths
            return refresh ?: fail("no exact refresh was expected")
        }

        suspend fun checksums(paths: List<String>): Map<String, Long>? {
            if (!readAllowed) fail<Unit>("a checksum was read after the exact refresh failed")
            if (readPaths.isNotEmpty()) fail<Unit>("the inputs were read twice")
            readPaths += paths
            return read
        }
    }

    private suspend fun compare(saved: Map<String, Long>, inputs: List<String>, effects: ScriptedEffects) =
        compareGradleInputChecksums(saved, inputs, root, effects::refreshExternal, effects::checksums)

    @Test
    fun `an unchanged input outside the root keeps the saved model after its exact refresh`() = runTest {
        val saved = mapOf(settings to 11L, userHomeProperties to 22L)
        val effects = ScriptedEffects(ExternalGradleInputRefresh.REFRESHED, saved)

        val reuse = compare(saved, listOf(settings, userHomeProperties), effects)

        assertEquals(ManagedImportReuse.CURRENT, reuse)
        assertEquals(listOf(listOf(userHomeProperties)), effects.refreshed)
        assertEquals(listOf(listOf(settings, userHomeProperties)), effects.readPaths)
    }

    @Test
    fun `a changed input outside the root requires an import`() = runTest {
        val saved = mapOf(settings to 11L, userHomeProperties to 22L)
        val effects =
            ScriptedEffects(ExternalGradleInputRefresh.REFRESHED, mapOf(settings to 11L, userHomeProperties to 23L))

        assertEquals(ManagedImportReuse.INPUTS_CHANGED, compare(saved, listOf(settings, userHomeProperties), effects))
    }

    @Test
    fun `an unfinished exact refresh rejects reuse before any checksum is read`() = runTest {
        val saved = mapOf(settings to 11L, userHomeProperties to 22L)
        val effects = ScriptedEffects(ExternalGradleInputRefresh.UNREFRESHED, null, readAllowed = false)

        val reuse = compare(saved, listOf(settings, userHomeProperties), effects)

        assertEquals(ManagedImportReuse.EXTERNAL_INPUTS_UNREFRESHED, reuse)
        assertEquals(emptyList<List<String>>(), effects.readPaths)
    }

    @Test
    fun `inputs inside the root need no exact refresh`() = runTest {
        val saved = mapOf(settings to 11L, build to 12L)
        val effects = ScriptedEffects(refresh = null, read = saved)

        assertEquals(ManagedImportReuse.CURRENT, compare(saved, listOf(settings, build), effects))
        assertEquals(emptyList<List<String>>(), effects.refreshed)
    }

    @Test
    fun `a sibling directory that shares the root prefix is outside the root`() = runTest {
        val sibling = "/work/project-other/gradle.properties"
        val saved = mapOf(settings to 11L, sibling to 33L)
        val effects = ScriptedEffects(ExternalGradleInputRefresh.REFRESHED, saved)

        compare(saved, listOf(settings, sibling), effects)

        assertEquals(listOf(listOf(sibling)), effects.refreshed)
    }

    @Test
    fun `an input the file system view cannot read rejects reuse`() = runTest {
        val saved = mapOf(settings to 11L, userHomeProperties to 22L)
        val effects = ScriptedEffects(ExternalGradleInputRefresh.REFRESHED, read = null)

        assertEquals(
            ManagedImportReuse.INPUTS_UNAVAILABLE,
            compare(saved, listOf(settings, userHomeProperties), effects),
        )
    }

    @Test
    fun `a zero checksum names no content, as in the saved tracker`() = runTest {
        val saved = mapOf(settings to 11L)
        val effects = ScriptedEffects(refresh = null, read = mapOf(settings to 11L, build to 0L))

        assertEquals(ManagedImportReuse.CURRENT, compare(saved, listOf(settings, build), effects))
    }
}

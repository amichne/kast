package io.github.amichne.kast.workspace.intellij.read.hosted

import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import java.nio.file.Path
import java.util.concurrent.CancellationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Each search gives a new file, so a result also shows which search it is from. */
class HostedOtherLanguageSourcesTest {
    private var searches = 0
    private val sources = HostedOtherLanguageSources { listOf(result(++searches)) }

    @Test
    fun `reads of an equal authority share one search`() {
        val overlapping = List(2) { sources.under(authority(1)) }
        assertEquals(listOf(listOf(result(1)), listOf(result(1))), overlapping.map { it() })
        assertEquals(listOf(result(1)), sources.under(authority(1))())
    }

    @Test
    fun `a read that needs no file of another language searches for none`() {
        val _ = sources.under(authority(1))
        assertEquals(0, searches)
    }

    /** An edit can add a file, so a read under another authority must search again. */
    @Test
    fun `another authority searches again, and so does the return to the first one`() {
        assertEquals(
            listOf(1, 2, 3).map { listOf(result(it)) },
            listOf(1L, 2L, 1L).map { sources.under(authority(it))() },
        )
    }

    @Test
    fun `a search under a moved authority reaches no later read`() {
        val moved = sources.under(authority(1))
        val current = sources.under(authority(2))
        assertEquals(listOf(result(1)), moved())
        assertEquals(listOf(result(2)), current())
    }

    @Test
    fun `a cancelled search leaves the search to the next read`() {
        var cancelled = false
        val interrupted = HostedOtherLanguageSources {
            if (!cancelled) {
                cancelled = true
                throw CancellationException("cancelled")
            }
            listOf(result(1))
        }
        val _ =
            assertThrows(CancellationException::class.java) {
                val _ = interrupted.under(authority(1))()
            }
        assertEquals(listOf(result(1)), interrupted.under(authority(1))())
    }

    private fun result(search: Int): Path = Path.of("/workspace/Found$search.groovy")

    private fun authority(generation: Long) =
        SemanticReadLease(
            (CanonicalWorkspaceRoot.fromCanonicalPath(Path.of("/workspace")) as Refinement.Refined).value,
            (readTestGeneration(generation) as Refinement.Refined).value,
        )
}

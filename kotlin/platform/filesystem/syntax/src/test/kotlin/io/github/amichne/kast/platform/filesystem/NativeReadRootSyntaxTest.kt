package io.github.amichne.kast.platform.filesystem

import io.github.amichne.kast.kernel.LiveReadContentView
import io.github.amichne.kast.kernel.LiveReadEvidence
import io.github.amichne.kast.kernel.LiveReadEvidenceFailure
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class NativeReadRootSyntaxTest {
    private val host = UUID(0L, 1L)

    @Test
    fun `invalid root takes precedence over invalid epoch and version`(@TempDir parent: Path) {
        for (raw in listOf("", "relative", "nul\u0000inside", "$parent/./a", "$parent/a/../b")) {
            for (epoch in listOf(-1L, 0L, 1L)) {
                for (version in listOf(0, LiveReadEvidence.VERSION)) {
                    assertEquals(Refinement.Rejected(LiveReadEvidenceFailure.INVALID_ROOT), decode(raw, epoch, version))
                }
            }
        }
    }

    @Test
    fun `valid syntax admits an absent path and keeps the original spelling`(@TempDir parent: Path) {
        val missing = parent.resolve("missing-λ")
        val original = "$parent//missing-λ/"
        assertFalse(Files.exists(missing))
        assertEquals(missing, Path.of(original))
        val admitted = decode(original, Long.MAX_VALUE, LiveReadEvidence.VERSION) as Refinement.Refined
        assertEquals(original, admitted.value.workspaceRoot)
        assertEquals(host, admitted.value.host)
        assertEquals(Long.MAX_VALUE, admitted.value.epoch)
        assertFalse(Files.exists(missing))
    }

    @Test
    fun `epoch precedes version after root admission`(@TempDir parent: Path) {
        val root = parent.toString()
        for (epoch in listOf(Long.MIN_VALUE, -1L, 0L)) {
            assertEquals(Refinement.Rejected(LiveReadEvidenceFailure.INVALID_EPOCH), decode(root, epoch, 2))
        }
        assertEquals(Refinement.Rejected(LiveReadEvidenceFailure.UNSUPPORTED_VERSION), decode(root, 1L, 2))
    }

    private fun decode(root: String, epoch: Long, version: Int) =
        nativeReadRootSyntax.decode(root, host, epoch, LiveReadContentView.SAVED_PSI_COMMITTED, version)
}

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.ScriptedFiles
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.bytes
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.manifest
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.path
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.set
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Kast 1.x reads only format 2 and names the migration for each pre-1.0.0 file it refuses. */
class DeclaredEffectSetFormatTest {
    @Test
    fun `a format 1 manifest is retired, not unknown`() {
        val files = ScriptedFiles(String(bytes(manifest())).replaceFirst(CURRENT, RETIRED).toByteArray(), emptyMap())
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.RetiredFormat(CallbackEffectDocumentSource.Manifest)),
            DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
        )
    }

    @Test
    fun `a format 1 set file is retired and names the file`() {
        val raw = String(bytes(set())).replaceFirst(CURRENT, RETIRED).toByteArray()
        val files = ScriptedFiles(bytes(manifest(listOf("a.json"))), mapOf("a.json" to raw))
        assertEquals(
            Refinement.Rejected(
                DeclaredEffectSetFailure.RetiredFormat(CallbackEffectDocumentSource.EffectSet(path("a.json")))
            ),
            DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
        )
    }

    @Test
    fun `a legacy manifest rejects with or without a current manifest and reads no set`() {
        for (manifest in listOf(null, bytes(manifest(listOf("a.json"))))) {
            val files =
                ScriptedFiles(manifest, mapOf("a.json" to bytes(set())), legacy = LegacyManifestPresence.Present)
            assertEquals(
                Refinement.Rejected(DeclaredEffectSetFailure.LegacyManifest),
                DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
            )
            assertEquals(emptyList<String>(), files.reads)
        }
    }

    private companion object {
        const val CURRENT = "\"format\":2"
        const val RETIRED = "\"format\":1"
    }
}

package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.direct.CommandOperation
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.coordinator.DaemonCanonicalRead
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckQualification
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRejection
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckResult
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckSetDocument
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalDeclaredEffectsCheckCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.io.ByteArrayInputStream
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * `kast declared-effects check` reaches the Host through the session's canonical read, and the shell exit follows the
 * reply: a whole listing exits 0, and a listing with a rejected set, an already answered rule, or an unreadable
 * manifest exits 10.
 */
class PublicDeclaredEffectsCheckTest {
    // Budget: the Host reply is scripted at the session's canonical-read seam; no child, IDE, or socket.
    @Test
    fun `each reply keeps its document and maps to its shell exit`(@TempDir temporary: Path) {
        val directory = temporary.toRealPath()
        for ((outcome, expected) in cases()) {
            val (exit, reply) = check(directory, outcome)
            assertEquals(expected.exit, exit, expected.status)
            assertEquals(expected.reply, reply.getValue("type").jsonPrimitive.content, expected.status)
            val document = reply.getValue("document").jsonObject
            assertEquals(expected.status, document.getValue("status").jsonPrimitive.content)
            assertEquals("declared-effects.check", document.getValue("operation").jsonPrimitive.content)
        }
    }

    // Each pre-1.0.0 file reaches the shell with its failure type, the file it names, and the migration hint.
    @Test
    fun `a legacy manifest names both files and the migration`(@TempDir temporary: Path) {
        val directory = temporary.toRealPath()
        val legacy =
            QueryDeclaredEffectSetFailureDocument.LegacyManifest(
                text("kast-packs.json"),
                text("kast-declared-effects.json"),
            )
        val (legacyExit, legacyReply) = check(directory, rejected(legacy))
        assertEquals(PublicShellExit.SEMANTIC, legacyExit)
        val legacyCause = legacyReply.getValue("document").jsonObject.getValue("cause").jsonObject
        assertEquals("LEGACY_MANIFEST", legacyCause.field("type"))
        assertEquals("kast-packs.json", legacyCause.field("path"))
        assertEquals("kast-declared-effects.json", legacyCause.field("manifest"))
        assertEquals(
            "Move the patterns from kast-packs.json to kast-declared-effects.json under \"files\", " +
                "set \"format\" to 2, and delete kast-packs.json.",
            legacyCause.field("hint"),
        )
    }

    @Test
    fun `a retired manifest format names the manifest and its migration`(@TempDir temporary: Path) {
        val directory = temporary.toRealPath()
        val retiredManifest =
            QueryDeclaredEffectSetFailureDocument.RetiredFormat(
                text("kast-declared-effects.json"),
                QueryDeclaredEffectSetFailureDocument.RetiredFormat.Hint.MIGRATE_MANIFEST,
            )
        val (manifestExit, manifestReply) = check(directory, rejected(retiredManifest))
        assertEquals(PublicShellExit.SEMANTIC, manifestExit)
        val manifestCause = manifestReply.getValue("document").jsonObject.getValue("cause").jsonObject
        assertEquals("RETIRED_FORMAT", manifestCause.field("type"))
        assertEquals("kast-declared-effects.json", manifestCause.field("path"))
        assertEquals(
            "Set \"format\" to 2 and name the set files under \"files\", which replaces \"packs\".",
            manifestCause.field("hint"),
        )
    }

    @Test
    fun `a retired set format names the set file and its migration`(@TempDir temporary: Path) {
        val directory = temporary.toRealPath()
        val old = text("kast/effects/old.json")
        val retiredSet =
            OperationOutcome.Qualified(
                envelope(
                    listOf(
                        DeclaredEffectsCheckSetDocument.Rejected(
                            old,
                            QueryDeclaredEffectSetFailureDocument.RetiredFormat(
                                old,
                                QueryDeclaredEffectSetFailureDocument.RetiredFormat.Hint.MIGRATE_SET,
                            ),
                        )
                    )
                ),
                DeclaredEffectsCheckQualification.RULES_NOT_APPLIED,
            )
        val (setExit, setReply) = check(directory, CanonicalDeclaredEffectsCheckCliDocuments.project(retiredSet))
        assertEquals(PublicShellExit.SEMANTIC, setExit)
        val set = setReply.getValue("document").jsonObject.getValue("sets").jsonArray.single().jsonObject
        assertEquals("REJECTED", set.field("type"))
        assertEquals("kast/effects/old.json", set.field("path"))
        val failure = set.getValue("failure").jsonObject
        assertEquals("RETIRED_FORMAT", failure.field("type"))
        assertEquals("kast/effects/old.json", failure.field("path"))
        assertEquals(
            "Set \"format\" to 2 and list the rules under \"rules\", which replaces \"callbacks\".",
            failure.field("hint"),
        )
    }

    private fun check(directory: Path, outcome: ProjectedOperationOutcome): Pair<PublicShellExit, JsonObject> {
        val reads = mutableListOf<DaemonCanonicalRead>()
        val output =
            preparePublicCli(
                listOf("declared-effects", "check", "--json"),
                ByteArrayInputStream(byteArrayOf()),
                directory,
                session = { _ -> session(directory, reads, outcome.exit()) },
                invoke = { _, _ -> error("sets check runs no public tool") },
            )
        assertEquals(listOf<DaemonCanonicalRead>(DaemonCanonicalRead.DeclaredEffectsCheck), reads)
        return output.exit to Json.parseToJsonElement(output.text).jsonObject
    }

    private fun rejected(cause: QueryDeclaredEffectSetFailureDocument): ProjectedOperationOutcome =
        CanonicalDeclaredEffectsCheckCliDocuments.project(
            OperationOutcome.Rejected(DeclaredEffectsCheckRejection(cause))
        )

    private fun JsonObject.field(name: String): String = getValue(name).jsonPrimitive.content

    private fun cases(): List<Pair<ProjectedOperationOutcome, Expected>> {
        val broken = text("kast/effects/broken.json")
        val partial =
            OperationOutcome.Qualified(
                envelope(
                    listOf(
                        DeclaredEffectsCheckSetDocument.Rejected(
                            broken,
                            QueryDeclaredEffectSetFailureDocument.Malformed(broken),
                        )
                    )
                ),
                DeclaredEffectsCheckQualification.RULES_NOT_APPLIED,
            )
        // Every rule binds, but other evidence already gives each answer: the listing exits 10 with its own cause.
        val proven =
            OperationOutcome.Qualified(envelope(emptyList()), DeclaredEffectsCheckQualification.RULES_ALREADY_ANSWERED)
        val missing =
            OperationOutcome.Rejected(
                DeclaredEffectsCheckRejection(
                    QueryDeclaredEffectSetFailureDocument.ManifestMissing(text("kast-declared-effects.json"))
                )
            )
        return listOf(
            CanonicalDeclaredEffectsCheckCliDocuments.project(OperationOutcome.Complete(envelope(emptyList()))) to
                Expected(PublicShellExit.COMPLETE, "COMPLETE"),
            CanonicalDeclaredEffectsCheckCliDocuments.project(partial) to Expected(PublicShellExit.SEMANTIC, "PARTIAL"),
            CanonicalDeclaredEffectsCheckCliDocuments.project(proven) to Expected(PublicShellExit.SEMANTIC, "PARTIAL"),
            CanonicalDeclaredEffectsCheckCliDocuments.project(missing) to
                Expected(PublicShellExit.SEMANTIC, "REJECTED", "REJECTED_DOCUMENT"),
        )
    }

    private data class Expected(val exit: PublicShellExit, val status: String, val reply: String = status)

    private fun session(directory: Path, reads: MutableList<DaemonCanonicalRead>, exit: CliExit) =
        KastDirectToolSession(
            tools = emptySet(),
            root = { CanonicalRootDiscovery.Discovered(canonicalRootFixture(directory)) },
            invokePublic = { error("sets check runs no public tool") },
            beginInvocation = { AutoCloseable {} },
            invokeCommand = { operation ->
                reads += (operation as CommandOperation.Read).read
                exit
            },
        )

    private fun ProjectedOperationOutcome.exit(): CliExit =
        when (this) {
            is ProjectedOperationOutcome.Complete -> CliExit.Complete(document)
            is ProjectedOperationOutcome.Qualified -> CliExit.Qualified(document)
            is ProjectedOperationOutcome.Rejected -> CliExit.OperationRejected(document)
        }

    private fun envelope(sets: List<DeclaredEffectsCheckSetDocument>) =
        EvidenceEnvelope(
            CanonicalOperation.DECLARED_EFFECTS_CHECK.id,
            EvidenceBasis.Published(readTestGeneration(1).refined()),
            DeclaredEffectsCheckResult.of(sets),
        )

    private fun text(raw: String) = ProtocolText.parse(raw).refined()

    private fun <V> Refinement<V, *>.refined(): V = (this as Refinement.Refined).value
}

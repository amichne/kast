package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.DaemonCanonicalRead
import io.github.amichne.kast.cli.CliExit
import io.github.amichne.kast.cli.direct.DirectToolRegistration
import io.github.amichne.kast.cli.direct.KastDirectToolSession
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.EvidenceBasis
import io.github.amichne.kast.kernel.EvidenceEnvelope
import io.github.amichne.kast.kernel.OperationOutcome
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckSetDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckQualification
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckRejection
import io.github.amichne.kast.protocol.contract.DeclaredEffectsCheckResult
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.wire.presentation.CanonicalDeclaredEffectsCheckCliDocuments
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome
import java.io.ByteArrayInputStream
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/**
 * `kast declared-effects check` reaches the Host through the session's canonical read, and the shell exit follows the
 * reply: a whole listing exits 0, and a listing with a rejected set, a rule the compiler already proves, or an
 * unreadable manifest exits 10.
 */
class PublicDeclaredEffectsCheckTest {
    // Budget: the Host reply is scripted at the session's canonical-read seam; no child, IDE, or socket.
    @Test
    fun `each reply keeps its document and maps to its shell exit`(@TempDir temporary: Path) {
        val directory = temporary.toRealPath()
        for ((outcome, expected) in cases()) {
            val reads = mutableListOf<DaemonCanonicalRead>()
            val output =
                preparePublicCli(
                    listOf("declared-effects", "check", "--json"),
                    ByteArrayInputStream(byteArrayOf()),
                    directory,
                    session = { _, _ -> session(directory, reads, outcome.exit()) },
                    invoke = { _, _ -> error("sets check runs no public tool") },
                )
            assertEquals(listOf<DaemonCanonicalRead>(DaemonCanonicalRead.DeclaredEffectsCheck), reads, expected.status)
            assertEquals(expected.exit, output.exit, expected.status)
            val reply = Json.parseToJsonElement(output.text).jsonObject
            assertEquals(expected.reply, reply.getValue("type").jsonPrimitive.content, expected.status)
            val document = reply.getValue("document").jsonObject
            assertEquals(expected.status, document.getValue("status").jsonPrimitive.content)
            assertEquals("declared-effects.check", document.getValue("operation").jsonPrimitive.content)
        }
    }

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
        // Every rule binds, but the compiler already proves each answer: the listing exits 10 with its own cause.
        val proven =
            OperationOutcome.Qualified(envelope(emptyList()), DeclaredEffectsCheckQualification.RULES_COMPILER_PROVEN)
        val missing =
            OperationOutcome.Rejected(
                DeclaredEffectsCheckRejection(
                    QueryDeclaredEffectSetFailureDocument.ManifestMissing(text("kast-declared-effects.json"))
                )
            )
        return listOf(
            CanonicalDeclaredEffectsCheckCliDocuments.project(OperationOutcome.Complete(envelope(emptyList()))) to
                Expected(PublicShellExit.COMPLETE, "complete"),
            CanonicalDeclaredEffectsCheckCliDocuments.project(partial) to
                Expected(PublicShellExit.SEMANTIC, "partial"),
            CanonicalDeclaredEffectsCheckCliDocuments.project(proven) to
                Expected(PublicShellExit.SEMANTIC, "partial"),
            CanonicalDeclaredEffectsCheckCliDocuments.project(missing) to
                Expected(PublicShellExit.SEMANTIC, "rejected", "rejected_document"),
        )
    }

    private data class Expected(val exit: PublicShellExit, val status: String, val reply: String = status)

    private fun session(directory: Path, reads: MutableList<DaemonCanonicalRead>, exit: CliExit) =
        KastDirectToolSession(
            DirectToolRegistration.fromDocuments(emptyList()),
            { CanonicalRootDiscovery.Discovered(canonicalRootFixture(directory)) },
            { error("sets check runs no public tool") },
            beginInvocation = { AutoCloseable {} },
            invokeCanonical = { read ->
                reads += read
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

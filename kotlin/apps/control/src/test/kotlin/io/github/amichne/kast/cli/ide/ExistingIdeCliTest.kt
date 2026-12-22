package io.github.amichne.kast.cli.ide

import io.github.amichne.kast.appserver.ide.ExistingIdeClassName
import io.github.amichne.kast.appserver.ide.ExistingIdeDescriptor
import io.github.amichne.kast.appserver.ide.ExistingIdeDocuments
import io.github.amichne.kast.appserver.ide.ExistingIdeExchange
import io.github.amichne.kast.appserver.ide.ExistingIdeFailure
import io.github.amichne.kast.appserver.ide.ExistingIdeOperation
import io.github.amichne.kast.appserver.ide.ExistingIdeQualifiedClassName
import io.github.amichne.kast.appserver.ide.ExistingIdeSocketClient
import io.github.amichne.kast.appserver.ide.HostedEndpointOwnerPid
import io.github.amichne.kast.appserver.ide.admitLiveEvidence
import io.github.amichne.kast.distribution.managed.canonicalRootFixture
import io.github.amichne.kast.evidence.read.ReadRootSyntax
import io.github.amichne.kast.evidence.read.fixtures.readTestGeneration
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.FileSystems
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class ExistingIdeCliTest {
    @TempDir lateinit var temporary: Path
    private val root = canonicalRootFixture(Path.of("/workspace"))
    private val host = java.util.UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val descriptor =
        ExistingIdeDescriptor((HostedEndpointOwnerPid.parse("123") as Refinement.Refined).value, host)

    @Test
    fun `query response evidence must belong to the admitted live host and root`() {
        fun live(path: String, nonce: java.util.UUID) =
            io.github.amichne.kast.kernel.EvidenceBasis.Live(
                (ReadRootSyntax(FileSystems.getDefault())
                        .decode(
                            path,
                            nonce,
                            1,
                            io.github.amichne.kast.kernel.LiveReadContentView.SAVED_PSI_COMMITTED,
                            1,
                        ) as Refinement.Refined)
                    .value
            )
        assertEquals(Refinement.Refined(Unit), admitLiveEvidence(live("/workspace", host), root, descriptor))
        for (basis in
            listOf(
                live("/other", host),
                live("/workspace", java.util.UUID.fromString("00000000-0000-0000-0000-000000000002")),
                io.github.amichne.kast.kernel.EvidenceBasis.Published(
                    (readTestGeneration(1) as Refinement.Refined).value
                ),
            )) assertEquals(
            Refinement.Rejected(ExistingIdeFailure.RESPONSE_REJECTED),
            admitLiveEvidence(basis, root, descriptor),
        )
    }

    @Test
    fun `legacy endpoint selectors retain exact name admission`() {
        for (name in listOf("a.b", "*", "0Class", "x".repeat(513))) {
            assertTrue(ExistingIdeClassName.parse(name) is Refinement.Rejected)
        }
        for (name in
            listOf(
                ".Child",
                "example..Child",
                "example.Child.",
                "example.*",
                "example.0Child",
                "x".repeat(513),
                "a.".repeat(2048) + "C",
            )) {
            assertTrue(ExistingIdeQualifiedClassName.parse(name) is Refinement.Rejected)
        }
    }

    @Test
    fun `missing managed configuration rejects without creating endpoint state`() {
        val result = ExistingIdeSocketClient(temporary).query(root, ExistingIdeOperation.Status)
        assertEquals(ExistingIdeExchange.Rejected(ExistingIdeFailure.CONFIGURATION_REJECTED), result)
        assertFalse(Files.exists(temporary.resolve(".kast")))
    }

    @Test
    fun `supertype replies correlate exact compiler identity and detached publication`() {
        val operation =
            ExistingIdeOperation.Supertype(
                (ExistingIdeQualifiedClassName.parse("example.Child") as Refinement.Refined).value
            )
        fun declaration(name: String): String {
            val signature =
                listOf("canonical-signature-v1", "class-like", name).joinToString("") { "${it.toByteArray().size}:$it" }
            val identity =
                java.security.MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).joinToString("") {
                    "%02x".format(it)
                }
            return """{"file":"/workspace/Classes.kt","compilerIdentity":"canonical-signature-sha256-v1|$identity","canonicalSignature":"$signature","signature":{"kind":"class_like","qualifiedIdentity":"$name"},"documentStamp":1,"vfsStamp":1,"module":"fixture","gradleBuildRoot":"/workspace","gradleProject":":fixture","sourceRoot":"src","sourceKind":"PRODUCTION","provenanceAuthority":"cached_source_folder_flag"}"""
        }
        val valid =
            """{"schemaVersion":1,"outcome":"published","publication":"request_local_same_source_epoch","content":"saved_committed_ide_vfs","scope":"cached_gradle_source_folders","kind":"inheritors","stage":"RESULT_DETACHED","workspaceRoot":"/workspace","host":{"ideBuild":"test","kotlinBuild":"test"},"supertype":${declaration("example.Parent")},"inheritor":${declaration("example.Child")}}"""
        assertTrue(
            ExistingIdeDocuments.response(valid.toByteArray(), root, operation, descriptor)
                is ExistingIdeExchange.Received
        )
        for (invalid in
            listOf(
                valid.replace("example.Child", "other.Child"),
                valid.replace("/workspace", "/other"),
                valid.replace("RESULT_DETACHED", "SEMANTIC_READ"),
            )) {
            assertEquals(
                ExistingIdeExchange.Rejected(ExistingIdeFailure.RESPONSE_REJECTED),
                ExistingIdeDocuments.response(invalid.toByteArray(), root, operation, descriptor),
            )
        }
    }

    @Test
    fun `schema admits empty index evidence and rejects wrong names roots and duplicate fields`() {
        val operation = ExistingIdeOperation.Classes((ExistingIdeClassName.parse("Absent") as Refinement.Refined).value)
        val valid =
            """{"schemaVersion":1,"outcome":"published","publication":"request_local_same_source_epoch","content":"saved_committed_ide_vfs","scope":"cached_gradle_source_folders","kind":"classes","stage":"RESULT_DETACHED","workspaceRoot":"/workspace","host":{"ideBuild":"test","kotlinBuild":"test"},"name":"Absent","indexAuthority":"existing_ide_kotlin_stub_index","declarations":[]}"""
        assertTrue(
            ExistingIdeDocuments.response(valid.toByteArray(), root, operation, descriptor)
                is ExistingIdeExchange.Received
        )
        for (invalid in
            listOf(
                valid.replace("Absent", "Different"),
                valid.replace("/workspace", "/other"),
                valid.replace("RESULT_DETACHED", "SEMANTIC_READ"),
                valid.replace("\"name\":", "\"name\":\"Ignored\",\"name\":"),
                valid + "{}",
            )) {
            assertEquals(
                ExistingIdeExchange.Rejected(ExistingIdeFailure.RESPONSE_REJECTED),
                ExistingIdeDocuments.response(invalid.toByteArray(), root, operation, descriptor),
            )
        }
    }

    @Test
    fun `status binds the descriptor host identity and rejects unknown capabilities`() {
        val valid = HostedDescriptorFixture.status("/workspace", host)
        assertTrue(
            ExistingIdeDocuments.response(valid.toByteArray(), root, ExistingIdeOperation.Status, descriptor)
                is ExistingIdeExchange.Received
        )
        for (invalid in
            listOf(
                valid.replace("123", "124"),
                valid.replace("CLASS_LOOKUP", "IMPORT"),
                valid.replace("KAST_IDE_HOST", "KAST_IDE_ENDPOINT"),
            )) {
            assertTrue(
                ExistingIdeDocuments.response(invalid.toByteArray(), root, ExistingIdeOperation.Status, descriptor)
                    is ExistingIdeExchange.Rejected
            )
        }
    }
}

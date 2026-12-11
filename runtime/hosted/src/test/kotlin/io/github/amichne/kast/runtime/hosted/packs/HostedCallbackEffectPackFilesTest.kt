package io.github.amichne.kast.runtime.hosted.packs

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallbackEffectFileRead
import io.github.amichne.kast.protocol.contract.CallbackEffectGlobExpansion
import io.github.amichne.kast.protocol.contract.CallbackEffectPackDigest
import io.github.amichne.kast.protocol.contract.CallbackEffectPackGlob
import io.github.amichne.kast.protocol.contract.CallbackEffectPackPath
import io.github.amichne.kast.protocol.contract.CallbackEffectPackPatternDocument
import io.github.amichne.kast.protocol.contract.MAX_CALLBACK_EFFECT_DOCUMENT_BYTES
import io.github.amichne.kast.protocol.contract.MAX_CALLBACK_EFFECT_PACKS
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectRuleDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPacksDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDiscoveryDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionBudgetDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionKindDocument
import io.github.amichne.kast.protocol.contract.QueryFromDocument
import io.github.amichne.kast.protocol.contract.QueryMatchDocument
import io.github.amichne.kast.protocol.contract.QueryOutputDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.protocol.contract.QueryScopeDocument
import io.github.amichne.kast.protocol.contract.QueryStaticModelDocument
import io.github.amichne.kast.protocol.wire.CanonicalOperationWireBindings
import io.github.amichne.kast.protocol.wire.WireEncoding
import java.nio.file.Files
import java.nio.file.Path
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HostedCallbackEffectPackFilesTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `a run without packs reads no file and keeps the static basis`() {
        val root = temporary.resolve("workspace").also(Files::createDirectories)
        val request = run(packs = null)
        assertEquals(
            HostedCallbackEffectSelection.Unselected(request),
            (request.admitCallbackEffectPacks(root) as Refinement.Refined).value,
        )
    }

    @Test
    fun `a run with packs names each applied pack in its completion basis`() {
        val root = workspace()
        val admitted =
            (run(QueryCallbackEffectPacksDocument.All).admitCallbackEffectPacks(root) as Refinement.Refined).value
        val basis = (admitted as HostedCallbackEffectSelection.Selected).request.completionBasis
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1, basis.model)
        val pack = basis.packs.values.single()
        assertEquals("acme-steps", pack.id.value)
        assertEquals(3, pack.version.value)
        assertEquals(
            CallbackEffectPackDigest.of(Files.readAllBytes(root.resolve("kast/packs/steps.json"))),
            pack.sha256,
        )
        assertEquals(emptyList<QueryAppliedCallbackEffectRuleDocument>(), pack.rules.values)
    }

    @Test
    fun `a missing manifest rejects the run with a typed pack failure`() {
        val root = temporary.resolve("workspace").also(Files::createDirectories)
        assertEquals(
            Refinement.Rejected(
                QueryRunRejection.CallbackEffectPackRejected(
                    QueryCallbackEffectPackFailureDocument.ManifestMissing(text("kast-packs.json"))
                )
            ),
            run(QueryCallbackEffectPacksDocument.All).admitCallbackEffectPacks(root),
        )
    }

    @Test
    fun `glob expansion is sorted and walks only under the literal base`() {
        val root = workspace()
        Files.copy(resource("steps.json"), root.resolve("kast/packs/a.json"))
        Files.createDirectories(root.resolve("elsewhere"))
        Files.copy(resource("steps.json"), root.resolve("elsewhere/b.json"))
        assertEquals(
            CallbackEffectGlobExpansion.Matched(listOf(path("kast/packs/a.json"), path("kast/packs/steps.json"))),
            HostedCallbackEffectPackFiles(root).expand(glob("kast/packs/*.json")),
        )
        assertEquals(
            CallbackEffectGlobExpansion.Matched(emptyList()),
            HostedCallbackEffectPackFiles(root).expand(glob("absent/*.json")),
        )
    }

    @Test
    fun `unrelated files under a whole-tree glob never use up the match allowance`() {
        val root = workspace()
        val unrelated = Files.createDirectories(root.resolve("build/generated"))
        repeat(MAX_CALLBACK_EFFECT_PACKS * 3) { Files.writeString(unrelated.resolve("unrelated-$it.json"), "") }
        assertEquals(
            CallbackEffectGlobExpansion.Matched(listOf(path("kast/packs/steps.json"))),
            HostedCallbackEffectPackFiles(root).expand(glob("**/packs/*.json")),
        )
    }

    @Test
    fun `more matches than the pack limit stop the walk and are left for ingress to reject`() {
        val root = workspace()
        repeat(MAX_CALLBACK_EFFECT_PACKS * 2) { Files.writeString(root.resolve("kast/packs/extra-$it.json"), "") }
        val expansion = HostedCallbackEffectPackFiles(root).expand(glob("kast/packs/*.json"))
        assertEquals(MAX_CALLBACK_EFFECT_PACKS + 1, (expansion as CallbackEffectGlobExpansion.Matched).paths.size)
    }

    @Test
    fun `a link that leaves the workspace is outside it, for a base and for a file`() {
        val root = workspace()
        val outside = temporary.resolve("outside").also(Files::createDirectories)
        Files.copy(resource("steps.json"), outside.resolve("x.json"))
        Files.createSymbolicLink(root.resolve("linked"), outside)
        Files.createSymbolicLink(root.resolve("kast/packs/x.json"), outside.resolve("x.json"))
        val files = HostedCallbackEffectPackFiles(root)
        assertEquals(CallbackEffectGlobExpansion.OutsideWorkspace, files.expand(glob("linked/*.json")))
        assertEquals(CallbackEffectGlobExpansion.OutsideWorkspace, files.expand(glob("kast/packs/*.json")))
        assertEquals(CallbackEffectFileRead.Unreadable, files.read(path("kast/packs/x.json")))
    }

    @Test
    fun `reads are bounded and a missing file is missing`() {
        val root = workspace()
        Files.write(root.resolve("kast/packs/big.json"), ByteArray(MAX_CALLBACK_EFFECT_DOCUMENT_BYTES.toInt() + 1))
        val files = HostedCallbackEffectPackFiles(root)
        assertEquals(CallbackEffectFileRead.Oversized, files.read(path("kast/packs/big.json")))
        assertEquals(CallbackEffectFileRead.Missing, files.read(path("kast/packs/none.json")))
    }

    @Test
    fun `a pack selection crosses the Host wire unchanged`() {
        val request = run(QueryCallbackEffectPacksDocument.All)
        val encoded = (CanonicalOperationWireBindings.queryRun.encodeRequest(request) as WireEncoding.Encoded).document
        val hosted =
            com.google.gson.Gson().toJson(mapOf("type" to "QUERY_RUN", "root" to "/workspace", "document" to encoded))
        val admitted =
            (io.github.amichne.kast.runtime.hosted.HostedRequests.decode(hosted) as Refinement.Refined).value
                as io.github.amichne.kast.runtime.hosted.HostedRequest.Query
        assertEquals(QueryCallbackEffectPacksDocument.All, (admitted.request as QueryRunRequest.Run).packs)
    }

    private fun workspace(): Path {
        val root = temporary.resolve("workspace")
        Files.createDirectories(root.resolve("kast/packs"))
        Files.copy(resource("kast-packs.json"), root.resolve("kast-packs.json"))
        Files.copy(resource("steps.json"), root.resolve("kast/packs/steps.json"))
        return root
    }
}

private fun resource(name: String): java.io.InputStream =
    checkNotNull(HostedCallbackEffectPackFilesTest::class.java.getResourceAsStream("/callback-effect-packs/$name"))

private fun run(packs: QueryCallbackEffectPacksDocument?) =
    QueryRunRequest.Run(
        QueryFromDocument.Symbols(
            QueryDiscoveryDocument(
                QueryMatchDocument.All,
                QueryScopeDocument(bounded(listOf(text("main"))), null, null),
                bounded(listOf(QueryDeclarationKindDocument.CLASS)),
            )
        ),
        bounded(emptyList()),
        QueryOutputDocument.Symbols(bounded(emptyList())),
        QueryExecutionDocument(QueryExecutionKindDocument.EXHAUSTIVE, QueryExecutionBudgetDocument.INTERACTIVE),
        packs = packs,
    )

private fun glob(raw: String) =
    refined(CallbackEffectPackGlob.parse(refined(CallbackEffectPackPatternDocument.parse(raw))))

private fun path(raw: String) = refined(CallbackEffectPackPath.parse(raw))

private fun text(value: String) = refined(ProtocolText.parse(value))

private fun <T> bounded(values: List<T>) = refined(BoundedProtocolList.create(values))

private fun <Value> refined(refinement: Refinement<Value, *>): Value =
    when (refinement) {
        is Refinement.Refined -> refinement.value
        is Refinement.Rejected -> error("Fixture rejected: ${refinement.failure}")
    }

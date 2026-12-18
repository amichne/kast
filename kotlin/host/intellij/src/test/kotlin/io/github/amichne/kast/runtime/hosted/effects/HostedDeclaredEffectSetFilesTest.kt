package io.github.amichne.kast.runtime.hosted.effects

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.BoundedProtocolList
import io.github.amichne.kast.protocol.contract.CallbackEffectFileRead
import io.github.amichne.kast.protocol.contract.CallbackEffectGlobExpansion
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetDigest
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetGlob
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetPath
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetPatternDocument
import io.github.amichne.kast.protocol.contract.LegacyManifestPresence
import io.github.amichne.kast.protocol.contract.MAX_CALLBACK_EFFECT_DOCUMENT_BYTES
import io.github.amichne.kast.protocol.contract.MAX_DECLARED_EFFECT_SETS
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectRuleDocument
import io.github.amichne.kast.protocol.contract.QueryDeclarationKindDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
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

class HostedDeclaredEffectSetFilesTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `a run without sets reads no file and keeps the static basis`() {
        val root = temporary.resolve("workspace").also(Files::createDirectories)
        val request = run(sets = null)
        assertEquals(
            HostedCallbackEffectSelection.Unselected(request),
            (request.admitDeclaredEffectSets(root) as Refinement.Refined).value,
        )
    }

    @Test
    fun `a run with sets names each applied set in its completion basis`() {
        val root = workspace()
        val admitted =
            (run(QueryDeclaredEffectSetsDocument.All).admitDeclaredEffectSets(root) as Refinement.Refined).value
        val basis = (admitted as HostedCallbackEffectSelection.Selected).request.completionBasis
        assertEquals(QueryStaticModelDocument.COMPILER_RESOLVED_DECLARED_EFFECTS_V1, basis.id)
        val set = basis.declaredEffectSets.values.single()
        assertEquals("acme-steps", set.id.value)
        assertEquals(3, set.version.value)
        assertEquals(
            DeclaredEffectSetDigest.of(Files.readAllBytes(root.resolve("kast/effects/steps.json"))),
            set.sha256,
        )
        assertEquals(emptyList<QueryAppliedCallbackEffectRuleDocument>(), set.rules.values)
    }

    @Test
    fun `a missing manifest rejects the run with a typed set failure`() {
        val root = temporary.resolve("workspace").also(Files::createDirectories)
        assertEquals(
            Refinement.Rejected(
                QueryRunRejection.DeclaredEffectSetRejected(
                    QueryDeclaredEffectSetFailureDocument.ManifestMissing(text("kast-declared-effects.json"))
                )
            ),
            run(QueryDeclaredEffectSetsDocument.All).admitDeclaredEffectSets(root),
        )
    }

    @Test
    fun `a legacy manifest beside the current one rejects the run and names the migration`() {
        val root = workspace()
        Files.copy(resource("kast-declared-effects.json"), root.resolve("kast-packs.json"))
        assertEquals(LegacyManifestPresence.Present, HostedDeclaredEffectSetFiles(root).legacyManifest())
        assertEquals(
            Refinement.Rejected(
                QueryRunRejection.DeclaredEffectSetRejected(
                    QueryDeclaredEffectSetFailureDocument.LegacyManifest(
                        text("kast-packs.json"),
                        text("kast-declared-effects.json"),
                    )
                )
            ),
            run(QueryDeclaredEffectSetsDocument.All).admitDeclaredEffectSets(root),
        )
    }

    @Test
    fun `glob expansion is sorted and walks only under the literal base`() {
        val root = workspace()
        Files.copy(resource("steps.json"), root.resolve("kast/effects/a.json"))
        Files.createDirectories(root.resolve("elsewhere"))
        Files.copy(resource("steps.json"), root.resolve("elsewhere/b.json"))
        assertEquals(
            CallbackEffectGlobExpansion.Matched(listOf(path("kast/effects/a.json"), path("kast/effects/steps.json"))),
            HostedDeclaredEffectSetFiles(root).expand(glob("kast/effects/*.json")),
        )
        assertEquals(
            CallbackEffectGlobExpansion.Matched(emptyList()),
            HostedDeclaredEffectSetFiles(root).expand(glob("absent/*.json")),
        )
    }

    @Test
    fun `unrelated files under a whole-tree glob never use up the match allowance`() {
        val root = workspace()
        val unrelated = Files.createDirectories(root.resolve("build/generated"))
        repeat(MAX_DECLARED_EFFECT_SETS * 3) { Files.writeString(unrelated.resolve("unrelated-$it.json"), "") }
        assertEquals(
            CallbackEffectGlobExpansion.Matched(listOf(path("kast/effects/steps.json"))),
            HostedDeclaredEffectSetFiles(root).expand(glob("**/effects/*.json")),
        )
    }

    @Test
    fun `more matches than the set limit stop the walk and are left for ingress to reject`() {
        val root = workspace()
        repeat(MAX_DECLARED_EFFECT_SETS * 2) { Files.writeString(root.resolve("kast/effects/extra-$it.json"), "") }
        val expansion = HostedDeclaredEffectSetFiles(root).expand(glob("kast/effects/*.json"))
        assertEquals(MAX_DECLARED_EFFECT_SETS + 1, (expansion as CallbackEffectGlobExpansion.Matched).paths.size)
    }

    @Test
    fun `a link that leaves the workspace is outside it, for a base and for a file`() {
        val root = workspace()
        val outside = temporary.resolve("outside").also(Files::createDirectories)
        Files.copy(resource("steps.json"), outside.resolve("x.json"))
        Files.createSymbolicLink(root.resolve("linked"), outside)
        Files.createSymbolicLink(root.resolve("kast/effects/x.json"), outside.resolve("x.json"))
        val files = HostedDeclaredEffectSetFiles(root)
        assertEquals(CallbackEffectGlobExpansion.OutsideWorkspace, files.expand(glob("linked/*.json")))
        assertEquals(CallbackEffectGlobExpansion.OutsideWorkspace, files.expand(glob("kast/effects/*.json")))
        assertEquals(CallbackEffectFileRead.Unreadable, files.read(path("kast/effects/x.json")))
    }

    @Test
    fun `reads are bounded and a missing file is missing`() {
        val root = workspace()
        Files.write(root.resolve("kast/effects/big.json"), ByteArray(MAX_CALLBACK_EFFECT_DOCUMENT_BYTES.toInt() + 1))
        val files = HostedDeclaredEffectSetFiles(root)
        assertEquals(CallbackEffectFileRead.Oversized, files.read(path("kast/effects/big.json")))
        assertEquals(CallbackEffectFileRead.Missing, files.read(path("kast/effects/none.json")))
    }

    @Test
    fun `a set selection crosses the Host wire unchanged`() {
        val request = run(QueryDeclaredEffectSetsDocument.All)
        val encoded = (CanonicalOperationWireBindings.queryRun.encodeRequest(request) as WireEncoding.Encoded).document
        val hosted =
            com.google.gson.Gson().toJson(mapOf("type" to "QUERY_RUN", "root" to "/workspace", "document" to encoded))
        val admitted =
            (io.github.amichne.kast.runtime.hosted.HostedRequests.decode(hosted) as Refinement.Refined).value
                as io.github.amichne.kast.runtime.hosted.HostedRequest.Query
        assertEquals(QueryDeclaredEffectSetsDocument.All, (admitted.request as QueryRunRequest.Run).declaredEffects)
    }

    private fun workspace(): Path {
        val root = temporary.resolve("workspace")
        Files.createDirectories(root.resolve("kast/effects"))
        Files.copy(resource("kast-declared-effects.json"), root.resolve("kast-declared-effects.json"))
        Files.copy(resource("steps.json"), root.resolve("kast/effects/steps.json"))
        return root
    }
}

private fun resource(name: String): java.io.InputStream =
    checkNotNull(HostedDeclaredEffectSetFilesTest::class.java.getResourceAsStream("/declared-effect-sets/$name"))

private fun run(sets: QueryDeclaredEffectSetsDocument?) =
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
        declaredEffects = sets,
    )

private fun glob(raw: String) =
    refined(DeclaredEffectSetGlob.parse(refined(DeclaredEffectSetPatternDocument.parse(raw))))

private fun path(raw: String) = refined(DeclaredEffectSetPath.parse(raw))

private fun text(value: String) = refined(ProtocolText.parse(value))

private fun <T> bounded(values: List<T>) = refined(BoundedProtocolList.create(values))

private fun <Value> refined(refinement: Refinement<Value, *>): Value =
    when (refinement) {
        is Refinement.Refined -> refinement.value
        is Refinement.Rejected -> error("Fixture rejected: ${refinement.failure}")
    }

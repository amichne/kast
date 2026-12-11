package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class CallbackEffectPackIngressTest {
    @Test
    fun `each effect variant encodes with its discriminator and every required field`() {
        val encoded = Json.encodeToJsonElement(CallbackEffectPackDocument.serializer(), pack())
        assertEquals(expected("/callback-effect-pack.expected.json"), encoded)
    }

    @Test
    fun `the manifest encodes without an absent schema reference`() {
        val encoded = Json.encodeToJsonElement(CallbackEffectPackManifestDocument.serializer(), manifest())
        assertEquals(expected("/callback-effect-manifest.expected.json"), encoded)
    }

    @Test
    fun `a declared manifest loads each matched pack once, sorted by id, with the digest of its bytes`() {
        val steps = bytes(pack())
        val other = bytes(pack(id = "aaa-first", rules = listOf(inPlace("other"))))
        val files =
            ScriptedFiles(
                manifest = bytes(manifest(listOf("kast/packs/*.json", "kast/packs/steps.json"))),
                packs = mapOf("kast/packs/steps.json" to steps, "kast/packs/other.json" to other),
            )
        val loaded = refined(CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All))
        assertEquals(listOf("aaa-first", "acme-steps"), loaded.packs.map { it.id.value })
        assertEquals(listOf("kast/packs/other.json", "kast/packs/steps.json"), loaded.packs.map { it.path.value })
        assertEquals(sha256(other), loaded.packs.first().digest.value)
        assertEquals(listOf("kast/packs/other.json", "kast/packs/steps.json"), files.reads)
    }

    @Test
    fun `a named selection applies only the named packs`() {
        val files =
            ScriptedFiles(
                manifest = bytes(manifest(listOf("a.json", "b.json"))),
                packs = mapOf("a.json" to bytes(pack(id = "a")), "b.json" to bytes(pack(id = "b"))),
            )
        val loaded = refined(CallbackEffectPackIngress.load(files, named("b")))
        assertEquals(listOf("b"), loaded.packs.map { it.id.value })
    }

    @Test
    fun `an unknown pack id in the selection rejects`() {
        val files =
            ScriptedFiles(
                manifest = bytes(manifest(listOf("a.json"))),
                packs = mapOf("a.json" to bytes(pack(id = "a"))),
            )
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.UnknownPackId(packId("missing"))),
            CallbackEffectPackIngress.load(files, named("missing")),
        )
    }

    @Test
    fun `a missing manifest rejects`() {
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.ManifestMissing),
            CallbackEffectPackIngress.load(
                ScriptedFiles(manifest = null, packs = emptyMap()),
                CallbackEffectPackSelection.All,
            ),
        )
    }

    @Test
    fun `a malformed manifest and an unknown manifest format are different failures`() {
        val manifest = String(bytes(manifest()))
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Manifest)),
            load(manifest.dropLast(1) + ",\"extra\":true}"),
        )
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Manifest)),
            load(manifest.replaceFirst("\"format\":1", "\"format\":\"1\"")),
        )
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.UnknownFormat(CallbackEffectDocumentSource.Manifest)),
            load(manifest.replaceFirst("\"format\":1", "\"format\":2")),
        )
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Manifest)),
            load(String(bytes(manifest(emptyList())))),
        )
    }

    @Test
    fun `a malformed pack and an unknown pack format name the pack file`() {
        val source = CallbackEffectDocumentSource.Pack(path("a.json"))
        val pack = String(bytes(pack()))
        val cases =
            mapOf(
                pack.replaceFirst("\"type\":\"IN_PLACE\"", "\"type\":\"DEFERRED\"") to
                    CallbackEffectPackFailure.MalformedDocument(source),
                pack.replaceFirst("\"invocation\":\"EXACTLY_ONCE\"", "\"invocation\":\"ZERO_OR_MORE\"") to
                    CallbackEffectPackFailure.MalformedDocument(source),
                pack.replaceFirst("\"parameter\":0", "\"parameter\":-1") to
                    CallbackEffectPackFailure.MalformedDocument(source),
                pack.replaceFirst("\"callbacks\":[", "\"callbacks\":[],\"ignored\":[") to
                    CallbackEffectPackFailure.MalformedDocument(source),
                pack.replaceFirst("\"format\":1", "\"format\":7") to CallbackEffectPackFailure.UnknownFormat(source),
                String(bytes(pack(rules = emptyList()))) to CallbackEffectPackFailure.MalformedDocument(source),
            )
        for ((raw, failure) in cases) {
            val files = ScriptedFiles(bytes(manifest(listOf("a.json"))), mapOf("a.json" to raw.toByteArray()))
            assertEquals(
                Refinement.Rejected(failure),
                CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All),
            )
        }
    }

    @Test
    fun `a glob that matches no file rejects with the pattern`() {
        val files = ScriptedFiles(bytes(manifest(listOf("packs/*.json"))), mapOf("other/a.json" to bytes(pack())))
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.UnmatchedPattern(pattern("packs/*.json"))),
            CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All),
        )
    }

    @Test
    fun `a path outside the workspace root rejects before any file is read`() {
        for (raw in listOf("../shared/pack.json", "/etc/pack.json", "packs/../../pack.json", "C:/pack.json")) {
            val files = ScriptedFiles(bytes(manifest(listOf(raw))), emptyMap())
            assertEquals(
                Refinement.Rejected(CallbackEffectPackFailure.OutsideWorkspace(pattern(raw))),
                CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All),
            )
            assertTrue(files.reads.isEmpty())
        }
    }

    @Test
    fun `an unlistable directory names its pattern, not the manifest`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("kast/*.json"))),
                emptyMap(),
                expansion = CallbackEffectGlobExpansion.Unreadable,
            )
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.PatternUnreadable(pattern("kast/*.json"))),
            CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All),
        )
    }

    @Test
    fun `more matches than the pack limit reject before any pack is read`() {
        val paths = (0..MAX_CALLBACK_EFFECT_PACKS).map { path("kast/p$it.json") }
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("kast/*.json"))),
                emptyMap(),
                expansion = CallbackEffectGlobExpansion.Matched(paths),
            )
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.TooManyPacks),
            CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All),
        )
        assertEquals(emptyList<String>(), files.reads)
    }

    @Test
    fun `a link that leaves the workspace rejects as outside it`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("linked/*.json"))),
                emptyMap(),
                expansion = CallbackEffectGlobExpansion.OutsideWorkspace,
            )
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.OutsideWorkspace(pattern("linked/*.json"))),
            CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All),
        )
    }

    @Test
    fun `a duplicate pack id rejects with both files`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("*.json"))),
                mapOf("a.json" to bytes(pack(id = "same")), "b.json" to bytes(pack(id = "same", version = 2))),
            )
        assertEquals(
            Refinement.Rejected(
                CallbackEffectPackFailure.DuplicatePackId(packId("same"), path("a.json"), path("b.json"))
            ),
            CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All),
        )
    }

    @Test
    fun `a duplicate rule id rejects with the pack and rule`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("a.json"))),
                mapOf("a.json" to bytes(pack(rules = listOf(inPlace("twice"), inPlace("twice"))))),
            )
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.DuplicateRuleId(packId("acme-steps"), ruleId("twice"))),
            CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All),
        )
    }

    @Test
    fun `an oversized pack rejects without decoding`() {
        val files = ScriptedFiles(bytes(manifest(listOf("a.json"))), mapOf("a.json" to ByteArray(1_048_577)))
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.Oversized(CallbackEffectDocumentSource.Pack(path("a.json")))),
            CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All),
        )
    }

    @Test
    fun `the inventory lists every declared pack in path order, each with its own outcome`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("*.json"))),
                mapOf(
                    "a.json" to bytes(pack(id = "same")),
                    "b.json" to "{".toByteArray(),
                    "c.json" to bytes(pack(id = "same", version = 2)),
                    "d.json" to bytes(pack(id = "other")),
                ),
            )
        val loads = refined(CallbackEffectPackIngress.inventory(files))
        assertEquals(listOf("a.json", "b.json", "c.json", "d.json"), loads.map { it.path.value })
        assertEquals("same", (loads[0] as CallbackEffectPackLoad.Admitted).pack.id.value)
        assertEquals(
            CallbackEffectPackLoad.Rejected(
                path("b.json"),
                CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Pack(path("b.json"))),
            ),
            loads[1],
        )
        assertEquals(
            CallbackEffectPackLoad.Rejected(
                path("c.json"),
                CallbackEffectPackFailure.DuplicatePackId(packId("same"), path("a.json"), path("c.json")),
            ),
            loads[2],
        )
        assertEquals("other", (loads[3] as CallbackEffectPackLoad.Admitted).pack.id.value)
        // A bare selection applies every pack, so the first rejected file in path order rejects it.
        assertEquals(
            Refinement.Rejected(
                CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Pack(path("b.json")))
            ),
            CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All),
        )
    }

    @Test
    fun `a file whose pack id is unknown blocks a named selection, because it can declare a named pack`() {
        val broken = CallbackEffectPackFailure.MalformedDocument(CallbackEffectDocumentSource.Pack(path("a.json")))
        val files = ScriptedFiles(bytes(manifest(listOf("*.json"))), withFlow("a.json" to "{".toByteArray()))
        assertEquals(Refinement.Rejected(broken), CallbackEffectPackIngress.load(files, named("acme-flow")))
        // The broken file rejects before the selection is applied, so an unknown id does not hide it.
        assertEquals(Refinement.Rejected(broken), CallbackEffectPackIngress.load(files, named("nope")))
        val future = String(bytes(pack())).replaceFirst("\"format\":1", "\"format\":7").toByteArray()
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.UnknownFormat(CallbackEffectDocumentSource.Pack(path("a.json")))),
            CallbackEffectPackIngress.load(
                ScriptedFiles(bytes(manifest(listOf("*.json"))), withFlow("a.json" to future)),
                named("acme-flow"),
            ),
        )
    }

    @Test
    fun `a duplicate pack id rejects only a selection that names the duplicated pack`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("*.json"))),
                withFlow("a.json" to bytes(pack()), "b.json" to bytes(pack(version = 2))),
            )
        val duplicate =
            Refinement.Rejected(
                CallbackEffectPackFailure.DuplicatePackId(packId("acme-steps"), path("a.json"), path("b.json"))
            )
        assertEquals(
            listOf("acme-flow"),
            refined(CallbackEffectPackIngress.load(files, named("acme-flow"))).packs.map { it.id.value },
        )
        assertEquals(duplicate, CallbackEffectPackIngress.load(files, named("acme-steps")))
        assertEquals(duplicate, CallbackEffectPackIngress.load(files, named("acme-flow", "acme-steps")))
        assertEquals(duplicate, CallbackEffectPackIngress.load(files, CallbackEffectPackSelection.All))
    }

    @Test
    fun `a duplicate rule id rejects only a selection that names its pack`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("*.json"))),
                withFlow("a.json" to bytes(pack(id = "x", rules = listOf(inPlace("twice"), inPlace("twice"))))),
            )
        assertEquals(
            listOf("acme-flow"),
            refined(CallbackEffectPackIngress.load(files, named("acme-flow"))).packs.map { it.id.value },
        )
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.DuplicateRuleId(packId("x"), ruleId("twice"))),
            CallbackEffectPackIngress.load(files, named("x")),
        )
    }

    @Test
    fun `a bare selection is blocked by every rejected file and a named one only by a file that can declare it`() {
        val flow = packId("acme-flow")
        val other = CallbackEffectPackFileSubject.Identified(packId("acme-steps"))
        val cases =
            listOf(
                Triple(CallbackEffectPackSelection.All, CallbackEffectPackFileSubject.Unidentified, true),
                Triple(CallbackEffectPackSelection.All, other, true),
                Triple(named("acme-flow"), CallbackEffectPackFileSubject.Unidentified, true),
                Triple(named("acme-flow"), CallbackEffectPackFileSubject.Identified(flow), true),
                Triple(named("acme-flow"), other, false),
            )
        for ((selection, subject, blocks) in cases)
            assertEquals(
                if (blocks) CallbackEffectPackSelectionBlock.BLOCKS else CallbackEffectPackSelectionBlock.SPARES,
                CallbackEffectPackSelectionBlock.of(selection, subject),
                "$selection $subject",
            )
        val source = CallbackEffectDocumentSource.Pack(path("a.json"))
        val subjects =
            mapOf(
                CallbackEffectPackFailure.Unreadable(source) to CallbackEffectPackFileSubject.Unidentified,
                CallbackEffectPackFailure.Oversized(source) to CallbackEffectPackFileSubject.Unidentified,
                CallbackEffectPackFailure.MalformedDocument(source) to CallbackEffectPackFileSubject.Unidentified,
                CallbackEffectPackFailure.UnknownFormat(source) to CallbackEffectPackFileSubject.Unidentified,
                CallbackEffectPackFailure.DuplicatePackId(flow, path("a.json"), path("b.json")) to
                    CallbackEffectPackFileSubject.Identified(flow),
                CallbackEffectPackFailure.DuplicateRuleId(flow, ruleId("twice")) to
                    CallbackEffectPackFileSubject.Identified(flow),
            )
        for ((failure, subject) in subjects) assertEquals(subject, failure.subject, "$failure")
    }

    @Test
    fun `a manifest failure rejects the whole inventory`() {
        assertEquals(
            Refinement.Rejected(CallbackEffectPackFailure.ManifestMissing),
            CallbackEffectPackIngress.inventory(ScriptedFiles(null, emptyMap())),
        )
    }

    @Test
    fun `globs match whole segments with star, question mark, and double star`() {
        val glob = refined(CallbackEffectPackGlob.parse(pattern("kast/**/*-pack.json")))
        assertEquals(listOf("kast"), glob.base)
        assertTrue(glob.matches(path("kast/a-pack.json")))
        assertTrue(glob.matches(path("kast/x/y/a-pack.json")))
        assertTrue(!glob.matches(path("kast/a-pack.json.bak")))
        assertTrue(!glob.matches(path("other/a-pack.json")))
        assertTrue(refined(CallbackEffectPackGlob.parse(pattern("p?.json"))).matches(path("p1.json")))
        assertEquals(
            Refinement.Rejected(CallbackEffectPatternFailure.INVALID),
            CallbackEffectPackGlob.parse(pattern("kast/**")),
        )
        assertEquals(
            Refinement.Rejected(CallbackEffectPatternFailure.INVALID),
            CallbackEffectPackGlob.parse(pattern("kast//a.json")),
        )
    }

    private fun load(manifest: String) =
        CallbackEffectPackIngress.load(
            ScriptedFiles(manifest.toByteArray(), emptyMap()),
            CallbackEffectPackSelection.All,
        )

    /** Case-owned files: a fixed manifest and pack bytes, recording every pack read. */
    private class ScriptedFiles(
        private val manifest: ByteArray?,
        private val packs: Map<String, ByteArray>,
        /** A scripted expansion answer; absent expands over [packs]. */
        private val expansion: CallbackEffectGlobExpansion? = null,
    ) : CallbackEffectPackFiles {
        val reads = mutableListOf<String>()

        override fun manifest(): CallbackEffectFileRead =
            manifest?.let { CallbackEffectFileRead.Found(it) } ?: CallbackEffectFileRead.Missing

        override fun expand(glob: CallbackEffectPackGlob): CallbackEffectGlobExpansion =
            expansion
                ?: CallbackEffectGlobExpansion.Matched(
                    packs.keys.map { path(it) }.filter { it.value.startsWith(glob.base.joinToString("/")) }
                )

        override fun read(path: CallbackEffectPackPath): CallbackEffectFileRead {
            reads += path.value
            return packs[path.value]?.let { CallbackEffectFileRead.Found(it) } ?: CallbackEffectFileRead.Missing
        }
    }
}

private fun pack(
    id: String = "acme-steps",
    version: Int = 3,
    rules: List<CallbackEffectRuleDocument> = listOf(invokedBy("steps-sequential"), inPlace("mock-every")),
) =
    CallbackEffectPackDocument(
        schema =
            refined(
                CallbackEffectSchemaReferenceDocument.parse("https://example.invalid/callback-effect-pack.schema.json")
            ),
        format = CallbackEffectFormatDocument.Current,
        pack =
            CallbackEffectPackIdentityDocument(packId(id), refined(CallbackEffectPackVersionDocument.parse(version))),
        callbacks = bounded(rules),
    )

private fun invokedBy(id: String) =
    CallbackEffectRuleDocument(
        id = ruleId(id),
        callable =
            CallbackEffectCallableDocument(
                name("com.acme.flow.Steps"),
                simple("sequential"),
                bounded(listOf(name("kotlin.Function0"))),
            ),
        parameter = refined(CallbackEffectParameterIndexDocument.parse(0)),
        effect = CallbackEffectDocument.InvokedBy(CallbackEffectMemberDocument(simple("run"), bounded(emptyList()))),
    )

private fun inPlace(id: String) =
    CallbackEffectRuleDocument(
        id = ruleId(id),
        callable =
            CallbackEffectCallableDocument(
                name("com.acme.test"),
                simple("every"),
                bounded(listOf(name("kotlin.Function1"))),
            ),
        parameter = refined(CallbackEffectParameterIndexDocument.parse(0)),
        effect = CallbackEffectDocument.InPlace(CallbackEffectInvocationDocument.EXACTLY_ONCE),
    )

private fun manifest(patterns: List<String> = listOf("kast/packs/*.json", "tools/acme-steps.json")) =
    CallbackEffectPackManifestDocument(
        format = CallbackEffectFormatDocument.Current,
        packs = bounded(patterns.map(::pattern)),
    )

private fun bytes(document: CallbackEffectPackDocument) =
    Json.encodeToString(CallbackEffectPackDocument.serializer(), document).toByteArray()

private fun bytes(document: CallbackEffectPackManifestDocument) =
    Json.encodeToString(CallbackEffectPackManifestDocument.serializer(), document).toByteArray()

private fun expected(resource: String) =
    Json.parseToJsonElement(checkNotNull(CallbackEffectPackIngressTest::class.java.getResource(resource)).readText())

private fun sha256(bytes: ByteArray) =
    java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))

/** The given files beside one healthy `acme-flow` pack that sorts after them. */
private fun withFlow(vararg files: Pair<String, ByteArray>): Map<String, ByteArray> =
    mapOf(*files) + ("z.json" to bytes(pack(id = "acme-flow", rules = listOf(inPlace("flow-once")))))

private fun named(vararg ids: String) = refined(CallbackEffectPackSelection.Named.of(ids.map(::packId)))

private fun packId(raw: String) = refined(CallbackEffectPackIdDocument.parse(raw))

private fun ruleId(raw: String) = refined(CallbackEffectRuleIdDocument.parse(raw))

private fun name(raw: String) = refined(CallbackEffectQualifiedNameDocument.parse(raw))

private fun simple(raw: String) = refined(CallbackEffectSimpleNameDocument.parse(raw))

private fun pattern(raw: String) = refined(CallbackEffectPackPatternDocument.parse(raw))

private fun path(raw: String) = refined(CallbackEffectPackPath.parse(raw))

private fun <Value> bounded(values: List<Value>) = refined(BoundedProtocolList.create(values))

private fun <Value> refined(refinement: Refinement<Value, *>): Value =
    when (refinement) {
        is Refinement.Refined -> refinement.value
        is Refinement.Rejected -> error("Fixture rejected: ${refinement.failure}")
    }

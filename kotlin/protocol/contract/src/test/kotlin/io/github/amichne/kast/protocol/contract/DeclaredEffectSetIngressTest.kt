package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.ScriptedFiles
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.bytes
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.expected
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.inPlace
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.manifest
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.named
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.set
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.setId
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.path
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.pattern
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.refined
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.ruleId
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetFixtures.sha256
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class DeclaredEffectSetIngressTest {
    @Test
    fun `each effect variant encodes with its discriminator and every required field`() {
        val encoded = Json.encodeToJsonElement(DeclaredEffectSetDocument.serializer(), set())
        assertEquals(expected("/declared-effect-set.expected.json"), encoded)
    }

    /** A rule without a receiver omits the key, as the expected set above shows; one with a receiver names it. */
    @Test
    fun `an extension rule encodes its receiver classifier beside the callable`() {
        val rule =
            inPlace("each").let {
                it.copy(
                    callable =
                        it.callable.copy(
                            receiver = refined(CallbackEffectQualifiedNameDocument.parse("kotlin.collections.Iterable"))
                        )
                )
            }
        val encoded = Json.encodeToJsonElement(CallbackEffectRuleDocument.serializer(), rule)
        assertEquals(expected("/callback-effect-rule-receiver.expected.json"), encoded)
        assertEquals(rule, Json.decodeFromJsonElement(CallbackEffectRuleDocument.serializer(), encoded))
    }

    @Test
    fun `the manifest encodes without an absent schema reference`() {
        val encoded = Json.encodeToJsonElement(DeclaredEffectSetManifestDocument.serializer(), manifest())
        assertEquals(expected("/declared-effect-manifest.expected.json"), encoded)
    }

    @Test
    fun `a declared manifest loads each matched set once, sorted by id, with the digest of its bytes`() {
        val steps = bytes(set())
        val other = bytes(set(id = "aaa-first", rules = listOf(inPlace("other"))))
        val files =
            ScriptedFiles(
                manifest = bytes(manifest(listOf("kast/effects/*.json", "kast/effects/steps.json"))),
                sets = mapOf("kast/effects/steps.json" to steps, "kast/effects/other.json" to other),
            )
        val loaded = refined(DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All))
        assertEquals(listOf("aaa-first", "acme-steps"), loaded.sets.map { it.id.value })
        assertEquals(listOf("kast/effects/other.json", "kast/effects/steps.json"), loaded.sets.map { it.path.value })
        assertEquals(sha256(other), loaded.sets.first().digest.value)
        assertEquals(listOf("kast/effects/other.json", "kast/effects/steps.json"), files.reads)
    }

    @Test
    fun `a named selection applies only the named sets`() {
        val files =
            ScriptedFiles(
                manifest = bytes(manifest(listOf("a.json", "b.json"))),
                sets = mapOf("a.json" to bytes(set(id = "a")), "b.json" to bytes(set(id = "b"))),
            )
        val loaded = refined(DeclaredEffectSetIngress.load(files, named("b")))
        assertEquals(listOf("b"), loaded.sets.map { it.id.value })
    }

    @Test
    fun `an unknown set id in the selection rejects`() {
        val files =
            ScriptedFiles(
                manifest = bytes(manifest(listOf("a.json"))),
                sets = mapOf("a.json" to bytes(set(id = "a"))),
            )
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.UnknownSetId(setId("missing"))),
            DeclaredEffectSetIngress.load(files, named("missing")),
        )
    }

    @Test
    fun `a missing manifest rejects`() {
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.ManifestMissing),
            DeclaredEffectSetIngress.load(
                ScriptedFiles(manifest = null, sets = emptyMap()),
                DeclaredEffectSetSelection.All,
            ),
        )
    }

    @Test
    fun `a malformed manifest and an unknown manifest format are different failures`() {
        val manifest = String(bytes(manifest()))
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.MalformedDocument(CallbackEffectDocumentSource.Manifest)),
            load(manifest.dropLast(1) + ",\"extra\":true}"),
        )
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.MalformedDocument(CallbackEffectDocumentSource.Manifest)),
            load(manifest.replaceFirst("\"format\":1", "\"format\":\"1\"")),
        )
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.UnknownFormat(CallbackEffectDocumentSource.Manifest)),
            load(manifest.replaceFirst("\"format\":1", "\"format\":2")),
        )
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.MalformedDocument(CallbackEffectDocumentSource.Manifest)),
            load(String(bytes(manifest(emptyList())))),
        )
    }

    @Test
    fun `a malformed set and an unknown set format name the set file`() {
        val source = CallbackEffectDocumentSource.EffectSet(path("a.json"))
        val set = String(bytes(set()))
        val cases =
            mapOf(
                set.replaceFirst("\"type\":\"IN_PLACE\"", "\"type\":\"DEFERRED\"") to
                    DeclaredEffectSetFailure.MalformedDocument(source),
                set.replaceFirst("\"invocation\":\"EXACTLY_ONCE\"", "\"invocation\":\"ZERO_OR_MORE\"") to
                    DeclaredEffectSetFailure.MalformedDocument(source),
                set.replaceFirst("\"parameter\":0", "\"parameter\":-1") to
                    DeclaredEffectSetFailure.MalformedDocument(source),
                set.replaceFirst("\"rules\":[", "\"rules\":[],\"ignored\":[") to
                    DeclaredEffectSetFailure.MalformedDocument(source),
                set.replaceFirst("\"format\":1", "\"format\":7") to DeclaredEffectSetFailure.UnknownFormat(source),
                String(bytes(set(rules = emptyList()))) to DeclaredEffectSetFailure.MalformedDocument(source),
            )
        for ((raw, failure) in cases) {
            val files = ScriptedFiles(bytes(manifest(listOf("a.json"))), mapOf("a.json" to raw.toByteArray()))
            assertEquals(
                Refinement.Rejected(failure),
                DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
            )
        }
    }

    @Test
    fun `a glob that matches no file rejects with the pattern`() {
        val files = ScriptedFiles(bytes(manifest(listOf("effects/*.json"))), mapOf("other/a.json" to bytes(set())))
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.UnmatchedPattern(pattern("effects/*.json"))),
            DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
        )
    }

    @Test
    fun `a path outside the workspace root rejects before any file is read`() {
        for (raw in listOf("../shared/set.json", "/etc/set.json", "effects/../../set.json", "C:/set.json")) {
            val files = ScriptedFiles(bytes(manifest(listOf(raw))), emptyMap())
            assertEquals(
                Refinement.Rejected(DeclaredEffectSetFailure.OutsideWorkspace(pattern(raw))),
                DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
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
            Refinement.Rejected(DeclaredEffectSetFailure.PatternUnreadable(pattern("kast/*.json"))),
            DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
        )
    }

    @Test
    fun `more matches than the set limit reject before any set is read`() {
        val paths = (0..MAX_DECLARED_EFFECT_SETS).map { path("kast/p$it.json") }
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("kast/*.json"))),
                emptyMap(),
                expansion = CallbackEffectGlobExpansion.Matched(paths),
            )
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.TooManySets),
            DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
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
            Refinement.Rejected(DeclaredEffectSetFailure.OutsideWorkspace(pattern("linked/*.json"))),
            DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
        )
    }

    @Test
    fun `a duplicate set id rejects with both files`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("*.json"))),
                mapOf("a.json" to bytes(set(id = "same")), "b.json" to bytes(set(id = "same", version = 2))),
            )
        assertEquals(
            Refinement.Rejected(
                DeclaredEffectSetFailure.DuplicateSetId(setId("same"), path("a.json"), path("b.json"))
            ),
            DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
        )
    }

    @Test
    fun `a duplicate rule id rejects with the set and rule`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("a.json"))),
                mapOf("a.json" to bytes(set(rules = listOf(inPlace("twice"), inPlace("twice"))))),
            )
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.DuplicateRuleId(setId("acme-steps"), ruleId("twice"))),
            DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
        )
    }

    @Test
    fun `an oversized set rejects without decoding`() {
        val files = ScriptedFiles(bytes(manifest(listOf("a.json"))), mapOf("a.json" to ByteArray(1_048_577)))
        assertEquals(
            Refinement.Rejected(
                DeclaredEffectSetFailure.Oversized(CallbackEffectDocumentSource.EffectSet(path("a.json")))
            ),
            DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
        )
    }

    @Test
    fun `the inventory lists every declared set in path order, each with its own outcome`() {
        val files =
            ScriptedFiles(
                bytes(manifest(listOf("*.json"))),
                mapOf(
                    "a.json" to bytes(set(id = "same")),
                    "b.json" to "{".toByteArray(),
                    "c.json" to bytes(set(id = "same", version = 2)),
                    "d.json" to bytes(set(id = "other")),
                ),
            )
        val loads = refined(DeclaredEffectSetIngress.inventory(files))
        assertEquals(listOf("a.json", "b.json", "c.json", "d.json"), loads.map { it.path.value })
        assertEquals("same", (loads[0] as DeclaredEffectSetLoad.Admitted).set.id.value)
        assertEquals(
            DeclaredEffectSetLoad.Rejected(
                path("b.json"),
                DeclaredEffectSetFailure.MalformedDocument(CallbackEffectDocumentSource.EffectSet(path("b.json"))),
            ),
            loads[1],
        )
        assertEquals(
            DeclaredEffectSetLoad.Rejected(
                path("c.json"),
                DeclaredEffectSetFailure.DuplicateSetId(setId("same"), path("a.json"), path("c.json")),
            ),
            loads[2],
        )
        assertEquals("other", (loads[3] as DeclaredEffectSetLoad.Admitted).set.id.value)
        // A bare selection applies every set, so the first rejected file in path order rejects it.
        assertEquals(
            Refinement.Rejected(
                DeclaredEffectSetFailure.MalformedDocument(CallbackEffectDocumentSource.EffectSet(path("b.json")))
            ),
            DeclaredEffectSetIngress.load(files, DeclaredEffectSetSelection.All),
        )
    }

    @Test
    fun `a manifest failure rejects the whole inventory`() {
        assertEquals(
            Refinement.Rejected(DeclaredEffectSetFailure.ManifestMissing),
            DeclaredEffectSetIngress.inventory(ScriptedFiles(null, emptyMap())),
        )
    }

    @Test
    fun `globs match whole segments with star, question mark, and double star`() {
        val glob = refined(DeclaredEffectSetGlob.parse(pattern("kast/**/*-set.json")))
        assertEquals(listOf("kast"), glob.base)
        assertTrue(glob.matches(path("kast/a-set.json")))
        assertTrue(glob.matches(path("kast/x/y/a-set.json")))
        assertTrue(!glob.matches(path("kast/a-set.json.bak")))
        assertTrue(!glob.matches(path("other/a-set.json")))
        assertTrue(refined(DeclaredEffectSetGlob.parse(pattern("p?.json"))).matches(path("p1.json")))
        assertEquals(
            Refinement.Rejected(CallbackEffectPatternFailure.INVALID),
            DeclaredEffectSetGlob.parse(pattern("kast/**")),
        )
        assertEquals(
            Refinement.Rejected(CallbackEffectPatternFailure.INVALID),
            DeclaredEffectSetGlob.parse(pattern("kast//a.json")),
        )
    }

    private fun load(manifest: String) =
        DeclaredEffectSetIngress.load(
            ScriptedFiles(manifest.toByteArray(), emptyMap()),
            DeclaredEffectSetSelection.All,
        )
}

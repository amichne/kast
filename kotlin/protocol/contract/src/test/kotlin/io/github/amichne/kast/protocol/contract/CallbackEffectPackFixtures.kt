package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.json.Json

/** Pack documents, files, and refined primitives the pack ingress tests share. */
internal object CallbackEffectPackFixtures {
    /** Case-owned files: a fixed manifest and pack bytes, recording every pack read. */
    class ScriptedFiles(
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

    fun pack(
        id: String = "acme-steps",
        version: Int = 3,
        rules: List<CallbackEffectRuleDocument> = listOf(invokedBy("steps-sequential"), inPlace("mock-every")),
    ) =
        CallbackEffectPackDocument(
            schema =
                refined(
                    CallbackEffectSchemaReferenceDocument.parse(
                        "https://example.invalid/callback-effect-pack.schema.json"
                    )
                ),
            format = CallbackEffectFormatDocument.Current,
            pack =
                CallbackEffectPackIdentityDocument(
                    packId(id),
                    refined(CallbackEffectPackVersionDocument.parse(version)),
                ),
            callbacks = bounded(rules),
        )

    fun invokedBy(id: String) =
        CallbackEffectRuleDocument(
            id = ruleId(id),
            callable =
                CallbackEffectCallableDocument(
                    name("com.acme.flow.Steps"),
                    simple("sequential"),
                    bounded(listOf(name("kotlin.Function0"))),
                ),
            parameter = refined(CallbackEffectParameterIndexDocument.parse(0)),
            effect =
                CallbackEffectDocument.InvokedBy(CallbackEffectMemberDocument(simple("run"), bounded(emptyList()))),
        )

    fun inPlace(id: String) =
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

    fun manifest(patterns: List<String> = listOf("kast/packs/*.json", "tools/acme-steps.json")) =
        CallbackEffectPackManifestDocument(
            format = CallbackEffectFormatDocument.Current,
            packs = bounded(patterns.map(::pattern)),
        )

    fun bytes(document: CallbackEffectPackDocument) =
        Json.encodeToString(CallbackEffectPackDocument.serializer(), document).toByteArray()

    fun bytes(document: CallbackEffectPackManifestDocument) =
        Json.encodeToString(CallbackEffectPackManifestDocument.serializer(), document).toByteArray()

    fun expected(resource: String) =
        Json.parseToJsonElement(checkNotNull(CallbackEffectPackFixtures::class.java.getResource(resource)).readText())

    fun sha256(bytes: ByteArray) =
        java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))

    /** The given files beside one healthy `acme-flow` pack that sorts after them. */
    fun withFlow(vararg files: Pair<String, ByteArray>): Map<String, ByteArray> =
        mapOf(*files) + ("z.json" to bytes(pack(id = "acme-flow", rules = listOf(inPlace("flow-once")))))

    fun named(vararg ids: String) = refined(CallbackEffectPackSelection.Named.of(ids.map(::packId)))

    fun packId(raw: String) = refined(CallbackEffectPackIdDocument.parse(raw))

    fun ruleId(raw: String) = refined(CallbackEffectRuleIdDocument.parse(raw))

    fun name(raw: String) = refined(CallbackEffectQualifiedNameDocument.parse(raw))

    fun simple(raw: String) = refined(CallbackEffectSimpleNameDocument.parse(raw))

    fun pattern(raw: String) = refined(CallbackEffectPackPatternDocument.parse(raw))

    fun path(raw: String) = refined(CallbackEffectPackPath.parse(raw))

    fun <Value> bounded(values: List<Value>) = refined(BoundedProtocolList.create(values))

    fun <Value> refined(refinement: Refinement<Value, *>): Value =
        when (refinement) {
            is Refinement.Refined -> refinement.value
            is Refinement.Rejected -> error("Fixture rejected: ${refinement.failure}")
        }
}

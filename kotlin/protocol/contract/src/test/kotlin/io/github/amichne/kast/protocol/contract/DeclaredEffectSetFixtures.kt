package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.json.Json

/** Declared effect set documents, files, and refined primitives the set ingress tests share. */
internal object DeclaredEffectSetFixtures {
    /** Case-owned files: a fixed manifest and set bytes, recording every set read. */
    class ScriptedFiles(
        private val manifest: ByteArray?,
        private val sets: Map<String, ByteArray>,
        /** A scripted expansion answer; absent expands over [sets]. */
        private val expansion: CallbackEffectGlobExpansion? = null,
        private val legacy: LegacyManifestPresence = LegacyManifestPresence.Absent,
    ) : DeclaredEffectSetFiles {
        val reads = mutableListOf<String>()

        override fun manifest(): CallbackEffectFileRead =
            manifest?.let { CallbackEffectFileRead.Found(it) } ?: CallbackEffectFileRead.Missing

        override fun legacyManifest(): LegacyManifestPresence = legacy

        override fun expand(glob: DeclaredEffectSetGlob): CallbackEffectGlobExpansion =
            expansion
                ?: CallbackEffectGlobExpansion.Matched(
                    sets.keys.map { path(it) }.filter { it.value.startsWith(glob.base.joinToString("/")) }
                )

        override fun read(path: DeclaredEffectSetPath): CallbackEffectFileRead {
            reads += path.value
            return sets[path.value]?.let { CallbackEffectFileRead.Found(it) } ?: CallbackEffectFileRead.Missing
        }
    }

    fun set(
        id: String = "acme-steps",
        version: Int = 3,
        rules: List<CallbackEffectRuleDocument> = listOf(invokedBy("steps-sequential"), inPlace("mock-every")),
    ) =
        DeclaredEffectSetDocument(
            schema =
                refined(
                    CallbackEffectSchemaReferenceDocument.parse(
                        "https://example.invalid/declared-effect-set.schema.json"
                    )
                ),
            format = CallbackEffectFormatDocument.Current,
            set =
                DeclaredEffectSetIdentityDocument(
                    setId(id),
                    refined(DeclaredEffectSetVersionDocument.parse(version)),
                ),
            rules = bounded(rules),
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

    fun manifest(patterns: List<String> = listOf("kast/effects/*.json", "tools/acme-steps.json")) =
        DeclaredEffectSetManifestDocument(
            format = CallbackEffectFormatDocument.Current,
            files = bounded(patterns.map(::pattern)),
        )

    fun bytes(document: DeclaredEffectSetDocument) =
        Json.encodeToString(DeclaredEffectSetDocument.serializer(), document).toByteArray()

    fun bytes(document: DeclaredEffectSetManifestDocument) =
        Json.encodeToString(DeclaredEffectSetManifestDocument.serializer(), document).toByteArray()

    fun expected(resource: String) =
        Json.parseToJsonElement(checkNotNull(DeclaredEffectSetFixtures::class.java.getResource(resource)).readText())

    fun sha256(bytes: ByteArray) =
        java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))

    /** The given files beside one healthy `acme-flow` set that sorts after them. */
    fun withFlow(vararg files: Pair<String, ByteArray>): Map<String, ByteArray> =
        mapOf(*files) + ("z.json" to bytes(set(id = "acme-flow", rules = listOf(inPlace("flow-once")))))

    fun named(vararg ids: String) = refined(DeclaredEffectSetSelection.Named.of(ids.map(::setId)))

    fun setId(raw: String) = refined(DeclaredEffectSetIdDocument.parse(raw))

    fun ruleId(raw: String) = refined(CallbackEffectRuleIdDocument.parse(raw))

    fun name(raw: String) = refined(CallbackEffectQualifiedNameDocument.parse(raw))

    fun simple(raw: String) = refined(CallbackEffectSimpleNameDocument.parse(raw))

    fun pattern(raw: String) = refined(DeclaredEffectSetPatternDocument.parse(raw))

    fun path(raw: String) = refined(DeclaredEffectSetPath.parse(raw))

    fun <Value> bounded(values: List<Value>) = refined(BoundedProtocolList.create(values))

    fun <Value> refined(refinement: Refinement<Value, *>): Value =
        when (refinement) {
            is Refinement.Refined -> refinement.value
            is Refinement.Rejected -> error("Fixture rejected: ${refinement.failure}")
        }
}

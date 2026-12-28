package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.CallbackEvidenceClassDocument
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetDigest
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetVersionDocument
import io.github.amichne.kast.protocol.contract.InPlaceProofKind
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractProvenanceDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.protocol.wire.presentation.CallbackInPlaceProofCliDocument
import io.github.amichne.kast.protocol.wire.presentation.RelationCallerAttributionCliDocument
import io.github.amichne.kast.protocol.wire.presentation.toCliDocument
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.elementNames
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Each caller attribution has one closed wire form, and the wire form keeps the rule that states it. */
class RelationCallerAttributionWireTest {
    /** A caller row and `declared-effects check` spell an in-place proof with the one [InPlaceProofKind]. */
    @Test
    fun `every in-place proof of a caller row spells an in-place proof kind`() {
        val rule = rule("acme-flow", 2, 'd', "flow.once")
        val cli =
            listOf(
                CallbackInPlaceProofCliDocument.CompilerScan,
                CallbackInPlaceProofCliDocument.BinaryContract,
                CallbackInPlaceProofCliDocument.DeclaredEffect(rule),
            )
        for (proof in cli) {
            val encoded = wireJson.encodeToJsonElement(CallbackInPlaceProofCliDocument.serializer(), proof)
            assertEquals(proof.kind.name, encoded.jsonObject.getValue("kind").jsonPrimitive.content)
        }
        val wire =
            listOf(
                CallbackInPlaceProofWireDocument.CompilerScan,
                CallbackInPlaceProofWireDocument.BinaryContract,
                CallbackInPlaceProofWireDocument.DeclaredEffect(rule),
            )
        for (proof in wire) {
            val encoded = wireJson.encodeToJsonElement(CallbackInPlaceProofWireDocument.serializer(), proof)
            assertEquals(proof.kind.name, encoded.jsonObject.getValue("kind").jsonPrimitive.content)
        }
        // The subclasses listed above are every subclass: the descriptors admit exactly these spellings.
        for (descriptor in
            listOf(
                CallbackInPlaceProofWireDocument.serializer().descriptor,
                CallbackInPlaceProofCliDocument.serializer().descriptor,
            )) {
            assertEquals(cli.map { it.kind.name }.toSet(), descriptor.getElementDescriptor(1).elementNames.toSet())
        }
        // A provenance that is itself an in-place proof kind spells that kind.
        for (provenance in QueryCallbackDependencyContractProvenanceDocument.entries) {
            if (provenance.name in InPlaceProofKind.entries.map { it.name }) {
                assertEquals(provenance.proof.name, provenance.name)
            }
        }
    }

    @Test
    fun `each attribution encodes its kind and evidence and decodes to the same document`() {
        val cases =
            listOf(
                RelationCallerAttributionDocument.Lexical to "lexical",
                RelationCallerAttributionDocument.CallbackInvoker(rule("acme-steps", 1, 'c', "steps.step")) to
                    "callback-invoker",
                RelationCallerAttributionDocument.CallbackInPlace(
                    CallbackInPlaceProofDocument.CompilerScan,
                    CallbackEvidenceClassDocument.SCANNED_BODY,
                ) to "callback-in-place-compiler-scan",
                RelationCallerAttributionDocument.CallbackInPlace(
                    CallbackInPlaceProofDocument.BinaryContract,
                    CallbackEvidenceClassDocument.ASSERTED_CONTRACT,
                ) to "callback-in-place-binary-contract",
                RelationCallerAttributionDocument.CallbackInPlace(
                    CallbackInPlaceProofDocument.DeclaredEffect(rule("acme-flow", 2, 'd', "flow.once")),
                    CallbackEvidenceClassDocument.DECLARED_RULE,
                ) to "callback-in-place-declared-effect",
                RelationCallerAttributionDocument.CallbackDeferred(
                    CallbackEvidenceClassDocument.REVIEWED_STANDARD_LIBRARY_CONTRACT
                ) to "callback-deferred",
            )
        for ((document, name) in cases) {
            val expected = fixture("$name.expected.json")
            assertEquals(
                wireJson.parseToJsonElement(expected),
                wireJson.encodeToJsonElement(
                    RelationCallerAttributionWireDocument.serializer(),
                    document.toWireDocument(),
                ),
                name,
            )
            assertEquals(
                WireDocumentConversion.Converted(document),
                wireJson.decodeFromString(RelationCallerAttributionWireDocument.serializer(), expected).toContract(),
                name,
            )
        }
    }

    @Test
    fun `an in-place row that claims more than its proof gives is rejected`() {
        val claimed =
            wireJson.decodeFromString(
                RelationCallerAttributionWireDocument.serializer(),
                fixture("stronger-than-proof.invalid.json"),
            )
        assertEquals(WireDocumentConversion.Rejected, claimed.toContract())
    }

    /** The public JSON of a row states the same class as the host wire. */
    @Test
    fun `the command-line attribution encodes the wire form`() {
        val rows =
            listOf(
                RelationCallerAttributionDocument.CallbackInvoker(rule("acme-steps", 1, 'c', "steps.step")),
                RelationCallerAttributionDocument.CallbackInPlace(
                    CallbackInPlaceProofDocument.CompilerScan,
                    CallbackEvidenceClassDocument.ASSERTED_CONTRACT,
                ),
                RelationCallerAttributionDocument.CallbackDeferred(
                    CallbackEvidenceClassDocument.REVIEWED_STANDARD_LIBRARY_CONTRACT
                ),
            )
        for (row in rows) {
            assertEquals(
                wireJson.encodeToJsonElement(
                    RelationCallerAttributionWireDocument.serializer(),
                    row.toWireDocument(),
                ),
                wireJson.encodeToJsonElement(
                    RelationCallerAttributionCliDocument.serializer(),
                    row.toCliDocument(),
                ),
            )
        }
    }

    @Test
    fun `an unknown kind or an in-place attribution without its proof or class is rejected`() {
        for (name in listOf("unknown-kind", "missing-proof", "missing-class")) {
            assertThrows(
                SerializationException::class.java,
                { ->
                    val _ =
                        wireJson.decodeFromString(
                            RelationCallerAttributionWireDocument.serializer(),
                            fixture("$name.invalid.json"),
                        )
                },
                name,
            )
        }
    }

    private fun rule(set: String, version: Int, digest: Char, rule: String) =
        QueryCallbackEffectRuleReferenceDocument(
            set = refined(DeclaredEffectSetIdDocument.parse(set)),
            version = refined(DeclaredEffectSetVersionDocument.parse(version)),
            sha256 = refined(DeclaredEffectSetDigest.parse(digest.toString().repeat(64))),
            rule = refined(CallbackEffectRuleIdDocument.parse(rule)),
        )

    private fun <Value> refined(value: Refinement<Value, *>): Value =
        when (value) {
            is Refinement.Refined -> value.value
            is Refinement.Rejected -> error(value.failure.toString())
        }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/caller-attribution/$name")).readText()
}

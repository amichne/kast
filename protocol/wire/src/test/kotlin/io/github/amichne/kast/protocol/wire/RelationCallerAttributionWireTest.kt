package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackEffectPackDigest
import io.github.amichne.kast.protocol.contract.CallbackEffectPackIdDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectPackVersionDocument
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Each caller attribution has one closed wire form, and the wire form keeps the rule that states it. */
class RelationCallerAttributionWireTest {
    @Test
    fun `each attribution encodes its kind and evidence and decodes to the same document`() {
        val cases =
            listOf(
                RelationCallerAttributionDocument.Lexical to "lexical",
                RelationCallerAttributionDocument.CallbackInvoker(rule("acme-steps", 1, 'c', "steps.step")) to
                    "callback-invoker",
                RelationCallerAttributionDocument.CallbackInPlace(CallbackInPlaceProofDocument.CompilerScan) to
                    "callback-in-place-compiler-scan",
                RelationCallerAttributionDocument.CallbackInPlace(CallbackInPlaceProofDocument.BinaryContract) to
                    "callback-in-place-binary-contract",
                RelationCallerAttributionDocument.CallbackInPlace(
                    CallbackInPlaceProofDocument.PackRule(rule("acme-flow", 2, 'd', "flow.once"))
                ) to "callback-in-place-pack-rule",
                RelationCallerAttributionDocument.CallbackDeferred to "callback-deferred",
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
                document,
                wireJson.decodeFromString(RelationCallerAttributionWireDocument.serializer(), expected).toContract(),
                name,
            )
        }
    }

    @Test
    fun `an unknown kind or an in-place attribution without its proof is rejected`() {
        for (name in listOf("unknown-kind", "missing-proof")) {
            assertThrows(
                SerializationException::class.java,
                { ->
                    wireJson.decodeFromString(
                        RelationCallerAttributionWireDocument.serializer(),
                        fixture("$name.invalid.json"),
                    )
                },
                name,
            )
        }
    }

    private fun rule(pack: String, version: Int, digest: Char, rule: String) =
        QueryCallbackEffectRuleReferenceDocument(
            pack = refined(CallbackEffectPackIdDocument.parse(pack)),
            version = refined(CallbackEffectPackVersionDocument.parse(version)),
            sha256 = refined(CallbackEffectPackDigest.parse(digest.toString().repeat(64))),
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

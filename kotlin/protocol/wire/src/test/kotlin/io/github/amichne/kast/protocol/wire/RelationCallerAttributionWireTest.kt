package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument
import io.github.amichne.kast.protocol.contract.CallbackInPlaceProofDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetDigest
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetVersionDocument
import io.github.amichne.kast.protocol.contract.InPlaceProofKind
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument
import io.github.amichne.kast.protocol.contract.RelationCallerAttributionDocument
import io.github.amichne.kast.protocol.wire.presentation.CallbackInPlaceProofCliDocument
import kotlinx.serialization.SerializationException
import kotlinx.serialization.descriptors.elementNames
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Each caller attribution has one closed wire form, and the wire form keeps the rule that states it. */
class RelationCallerAttributionWireTest {
    /** A caller row and `declared-effects check` spell an in-place proof with the same values. */
    @Test
    fun `every in-place proof of a caller row spells an in-place proof kind`() {
        val kinds = InPlaceProofKind.entries.map { it.name }.toSet()
        for (descriptor in
            listOf(
                CallbackInPlaceProofWireDocument.serializer().descriptor,
                CallbackInPlaceProofCliDocument.serializer().descriptor,
            )) {
            val spellings = descriptor.getElementDescriptor(1).elementNames.toSet()
            assertEquals(setOf("COMPILER_SCAN", "BINARY_CONTRACT", "DECLARED_EFFECT"), spellings)
            assertEquals(spellings, spellings intersect kinds)
        }
    }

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
                    CallbackInPlaceProofDocument.DeclaredEffect(rule("acme-flow", 2, 'd', "flow.once"))
                ) to "callback-in-place-declared-effect",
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

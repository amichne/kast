package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CompilerSignatureDocument
import io.github.amichne.kast.protocol.contract.CompilerSymbolEvidenceDocument
import io.github.amichne.kast.protocol.wire.presentation.CompilerSignatureCliDocument
import io.github.amichne.kast.protocol.wire.presentation.toCliDocument
import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertInstanceOf
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class EnumEntryCompilerSignatureWireTest {
    @Test
    fun `wire and CLI encode an enum entry signature with its own discriminator`() {
        val signature = CompilerSignatureWireDocument.EnumEntry("sample.Mode.ACTIVE")
        assertEquals(expected(), wireJson.encodeToJsonElement(CompilerSignatureWireDocument.serializer(), signature))
        val contract =
            assertInstanceOf(CompilerSignatureDocument.EnumEntry::class.java, signature.toContract().converted())
        assertEquals(signature, contract.toWireDocument())
        assertEquals(
            expected(),
            wireJson.encodeToJsonElement(CompilerSignatureCliDocument.serializer(), contract.toCliDocument()),
        )
        assertEquals(
            signature,
            wireJson.decodeFromString(CompilerSignatureWireDocument.serializer(), expected().toString()),
        )
    }

    @Test
    fun `an enum entry and a class with the same qualified name have different compiler identities`() {
        val entry = evidence(CompilerSignatureWireDocument.EnumEntry("sample.Mode.ACTIVE"))
        val type = evidence(CompilerSignatureWireDocument.ClassLike("sample.Mode.ACTIVE"))
        assertNotEquals(entry.identity, type.identity)
        assertEquals(WireDocumentConversion.Converted(entry), entry.toWireDocument().toContract())
        assertEquals(
            WireDocumentConversion.Rejected,
            entry.toWireDocument().copy(identity = type.identity.value).toContract(),
        )
    }

    @Test
    fun `the wire decoder rejects an enum entry without its identity or with an extra field`() {
        val raw = expected().toString()
        for (malformed in
            listOf(
                raw.replace(",\"qualified_identity\":\"sample.Mode.ACTIVE\"", ""),
                raw.dropLast(1) + ",\"extra\":true}",
                raw.replace("\"ENUM_ENTRY\"", "\"enum-constant\""),
            )) assertThrows(SerializationException::class.java) {
            val _ = wireJson.decodeFromString(CompilerSignatureWireDocument.serializer(), malformed)
        }
    }

    private fun evidence(signature: CompilerSignatureWireDocument): CompilerSymbolEvidenceDocument =
        when (val admitted = CompilerSymbolEvidenceDocument.fromSignature(signature.toContract().converted())) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> error("Fixture rejected: ${admitted.failure}")
        }

    private fun expected() =
        wireJson.parseToJsonElement(checkNotNull(javaClass.getResource("/symbol/enum-entry.json")).readText())

    private fun <T> WireDocumentConversion<T>.converted(): T =
        when (this) {
            is WireDocumentConversion.Converted -> value
            WireDocumentConversion.Rejected -> error("Fixture rejected")
        }
}

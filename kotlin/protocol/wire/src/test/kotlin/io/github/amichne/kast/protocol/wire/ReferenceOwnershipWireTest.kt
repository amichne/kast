package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.RelationOwnershipUnavailableCauseDocument
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument
import kotlinx.serialization.SerializationException
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

class ReferenceOwnershipWireTest {
    @Test
    fun `file and unavailable ownership encode closed evidence without a fabricated declaration`() {
        val cases =
            listOf(
                RelationReferenceOwnershipWireDocument.FileScoped(RelationReferenceContextDocument.ALIASED_IMPORT) to
                    fixture("file-scoped.expected.json"),
                RelationReferenceOwnershipWireDocument.Unavailable(
                    RelationOwnershipUnavailableCauseDocument.UNSUPPORTED_DECLARATION
                ) to fixture("unavailable.expected.json"),
            )
        for ((value, expected) in cases) {
            assertEquals(
                wireJson.parseToJsonElement(expected),
                wireJson.encodeToJsonElement(RelationReferenceOwnershipWireDocument.serializer(), value),
            )
        }
        assertThrows(SerializationException::class.java) {
            val _ =
                wireJson.decodeFromString(
                    RelationReferenceOwnershipWireDocument.serializer(),
                    fixture("unknown-context.invalid.json"),
                )
        }
        assertThrows(SerializationException::class.java) {
            val _ =
                wireJson.decodeFromString(
                    RelationReferenceOwnershipWireDocument.serializer(),
                    fixture("missing-type.invalid.json"),
                )
        }
    }

    @Test
    fun `local ownership encodes the exact local owner beside its enclosing declaration`() {
        val value = RelationReferenceOwnershipWireDocument.LocalDeclarationOwned(localSymbol(), enclosingSymbol())
        val expected = fixture("local-declaration-owned.expected.json")

        assertEquals(
            wireJson.parseToJsonElement(expected),
            wireJson.encodeToJsonElement(RelationReferenceOwnershipWireDocument.serializer(), value),
        )
        assertEquals(value, wireJson.decodeFromString(RelationReferenceOwnershipWireDocument.serializer(), expected))
        assertEquals(
            wireJson.parseToJsonElement(fixture("unavailable-enclosing.expected.json")),
            wireJson.encodeToJsonElement(
                RelationReferenceOwnershipWireDocument.serializer(),
                RelationReferenceOwnershipWireDocument.Unavailable(
                    RelationOwnershipUnavailableCauseDocument.ENCLOSING_DECLARATION_UNAVAILABLE
                ),
            ),
        )
        assertThrows(SerializationException::class.java) {
            val _ =
                wireJson.decodeFromString(
                    RelationReferenceOwnershipWireDocument.serializer(),
                    fixture("local-without-enclosing.invalid.json"),
                )
        }
    }

    private fun localSymbol() =
        SymbolWireDocument(
            selector = "exact:v4:local",
            kind = SymbolKindWireDocument.PROPERTY,
            name = "handler",
            qualifiedIdentity = null,
            file = "/workspace/Source.kt",
            range = SourceRangeWireDocument(40, 60),
            compilerEvidence =
                CompilerSymbolEvidenceWireDocument(
                    "compiler:local",
                    CompilerSignatureWireDocument.LocalProperty(
                        address =
                            LocalDeclarationAddressWireDocument(
                                file = LocalDeclarationFileWireDocument.Workspace("/workspace/Source.kt"),
                                kind = LocalDeclarationKindWireDocument.PROPERTY,
                                range = SourceRangeWireDocument(40, 60),
                                ownerIdentity = "canonical-signature-sha256-v1|" + "a".repeat(64),
                                ownerRange = SourceRangeWireDocument(0, 1_000),
                                lexicalOwners = emptyList(),
                            ),
                        returnType = "fixture.Handler",
                        mutability = LocalPropertyMutabilityWireDocument.VAL,
                    ),
                ),
        )

    private fun enclosingSymbol() =
        SymbolWireDocument(
            selector = "exact:v4:enclosing",
            kind = SymbolKindWireDocument.FUNCTION,
            name = "run",
            qualifiedIdentity = "fixture.Holder.run",
            file = "/workspace/Source.kt",
            range = SourceRangeWireDocument(0, 1_000),
            compilerEvidence =
                CompilerSymbolEvidenceWireDocument(
                    "compiler:enclosing",
                    CompilerSignatureWireDocument.Function(
                        qualifiedIdentity = "fixture.Holder.run",
                        receiver = CompilerReceiverWireDocument.Absent,
                        contextReceivers = emptyList(),
                        valueParameters = emptyList(),
                        typeParameterCount = 0,
                    ),
                ),
        )

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/reference-ownership/$name")).readText()
}

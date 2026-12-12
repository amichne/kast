package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.protocol.contract.QueryRelationFailureDocument
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class QueryRelationFailureWireTest {
    @Test
    fun `each relation failure encodes as its own fixed wire name`() {
        val encoded =
            Json.encodeToString(
                ListSerializer(QueryRelationFailureWireDocument.serializer()),
                QueryRelationFailureDocument.entries.map { it.toWireDocument() },
            )

        assertEquals(Json.encodeToString(ListSerializer(String.serializer()), EXPECTED_WIRE_NAMES), encoded)
    }

    @Test
    fun `a wire relation failure decodes to the contract value of the same name`() {
        val decoded =
            Json.decodeFromString(
                ListSerializer(QueryRelationFailureWireDocument.serializer()),
                Json.encodeToString(
                    ListSerializer(String.serializer()),
                    listOf("COMPILER_RUNTIME_FAILURE", "COMPILER_LINKAGE_FAILURE", "WORKSPACE_INDEX_UNAVAILABLE"),
                ),
            )

        assertEquals(
            listOf(
                QueryRelationFailureDocument.COMPILER_RUNTIME_FAILURE,
                QueryRelationFailureDocument.COMPILER_LINKAGE_FAILURE,
                QueryRelationFailureDocument.WORKSPACE_INDEX_UNAVAILABLE,
            ),
            decoded.map { it.toContract() },
        )
    }
}

/** Written out here, apart from both enums, so a renamed or missing value changes this test's result. */
private val EXPECTED_WIRE_NAMES =
    listOf(
        "WORKSPACE_NOT_READY",
        "WORKSPACE_ROOT_MISMATCH",
        "STALE_GENERATION",
        "SCOPE_REJECTED",
        "SCOPE_SOURCE_SET_NOT_IN_MODEL",
        "SCOPE_DIRECTORY_OUTSIDE_SOURCE_ROOTS",
        "SCOPE_DIRECTORY_ABSENT",
        "WORKSPACE_INDEX_UNAVAILABLE",
        "STALE_SELECTOR",
        "OUTSIDE_SCOPE",
        "AMBIGUOUS_SUBJECT",
        "UNSUPPORTED_SUBJECT",
        "COMPILER_IDENTITY_UNAVAILABLE",
        "CONTINUATION_CURSOR_MOVED",
        "COMPILER_CONTRACT_VIOLATION",
        "COMPILER_RUNTIME_FAILURE",
        "COMPILER_LINKAGE_FAILURE",
    )

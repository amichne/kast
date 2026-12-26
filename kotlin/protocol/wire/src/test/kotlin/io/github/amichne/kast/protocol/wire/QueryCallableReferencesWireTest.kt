package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceDocument
import io.github.amichne.kast.protocol.contract.QueryCallableReferenceReasonDocument
import io.github.amichne.kast.protocol.contract.QueryCallableReferences
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphObligationsDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test

/** Each reason that no caller row credits a callable reference has one closed wire form in the evidence summary. */
class QueryCallableReferencesWireTest {
    @Test
    fun `each reason encodes its type and decodes to the same references`() {
        val unavailable =
            QueryCallableReferenceReasonDocument.Unproven(
                QueryCallbackGraphCauseDocument.Unavailable(QueryCallbackFlowCauseDocument.UNSUPPORTED_CALLBACK_SUPPLY)
            )
        val unresolved =
            QueryCallableReferenceReasonDocument.Unproven(
                QueryCallbackGraphCauseDocument.Unresolved(
                    refined(
                        QueryCallbackGraphObligationsDocument.from(
                            listOf(QueryCallbackFlowCauseDocument.STORED_CALLBACK)
                        )
                    ),
                    QueryCallbackInvocationScanDocument.INCOMPLETE,
                )
            )
        val references =
            QueryCallableReferences.of(
                listOf(
                    reference(150, QueryCallableReferenceReasonDocument.SourceReference),
                    reference(120, QueryCallableReferenceReasonDocument.InvokedInPlace),
                    reference(24, unresolved),
                    reference(12, unavailable),
                    reference(64, QueryCallableReferenceReasonDocument.InvokedByCallee),
                    reference(40, QueryCallableReferenceReasonDocument.FunctionValue),
                    reference(90, QueryCallableReferenceReasonDocument.DependencyContract),
                )
            )
        val expected = fixture("callable-references.expected.json")

        assertEquals(
            wireJson.parseToJsonElement(expected),
            wireJson.encodeToJsonElement(QueryCallableReferences.serializer(), references),
        )
        assertEquals(references, wireJson.decodeFromString(QueryCallableReferences.serializer(), expected))
    }

    @Test
    fun `an unknown reason, an unproven reason without a cause or a listing past its total is rejected`() {
        for (name in
            listOf(
                "callable-reference-unknown-reason",
                "callable-reference-unproven-without-cause",
                "callable-references-past-total",
            )) {
            assertThrows(
                IllegalArgumentException::class.java,
                { ->
                    val _ =
                        wireJson.decodeFromString(QueryCallableReferences.serializer(), fixture("$name.invalid.json"))
                },
                name,
            )
        }
    }

    private fun reference(start: Int, reason: QueryCallableReferenceReasonDocument) =
        QueryCallableReferenceDocument(
            refined(ProtocolText.parse("Caller.kt")),
            refined(ProtocolOffset.parse(start)),
            reason,
        )

    private fun <Value> refined(value: Refinement<Value, *>): Value =
        when (value) {
            is Refinement.Refined -> value.value
            is Refinement.Rejected -> error(value.failure.toString())
        }

    private fun fixture(name: String): String =
        checkNotNull(javaClass.getResource("/caller-attribution/$name")).readText()
}

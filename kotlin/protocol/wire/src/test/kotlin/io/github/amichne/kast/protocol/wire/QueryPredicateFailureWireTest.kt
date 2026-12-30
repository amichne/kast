package io.github.amichne.kast.protocol.wire

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryItemFailureDocument
import io.github.amichne.kast.protocol.contract.QueryPredicateFailureDocument
import io.github.amichne.kast.protocol.contract.QueryReferenceDocument
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class QueryPredicateFailureWireTest {
    @Test
    fun `each reason that a filter gives for a declaration survives the wire`() {
        val token =
            when (val text = ProtocolText.parse("exact:v2:opaque")) {
                is Refinement.Refined -> text.value
                is Refinement.Rejected -> error(text.failure.toString())
            }
        val failures =
            QueryPredicateFailureDocument.entries.map {
                QueryItemFailureDocument.Predicate(QueryReferenceDocument.ExactSymbol(token), it)
            }

        assertEquals(failures.map { WireDocumentConversion.Converted(it) }, failures.map { it.toWire().toContract() })
    }
}

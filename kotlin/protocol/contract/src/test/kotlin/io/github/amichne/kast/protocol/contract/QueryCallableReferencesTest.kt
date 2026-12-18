package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class QueryCallableReferencesTest {
    @Test
    fun `references are ordered by file and offset and each is listed once`() {
        val late = reference("b.kt", 4)
        val early = reference("a.kt", 9)
        val first = reference("a.kt", 2)

        val references = QueryCallableReferences.of(listOf(late, early, first, early))

        assertEquals(listOf(first, early, late), references.listed.values)
        assertEquals(3, references.total.value)
    }

    @Test
    fun `references past the collection limit are counted and not listed`() {
        val references = QueryCallableReferences.of((0..MAX_PROTOCOL_ITEMS).map { reference("a.kt", it) })

        assertEquals(MAX_PROTOCOL_ITEMS + 1, references.total.value)
        assertEquals(MAX_PROTOCOL_ITEMS, references.listed.values.size)
        assertEquals(reference("a.kt", 0), references.listed.values.first())
    }

    private fun reference(file: String, start: Int) =
        QueryCallableReferenceDocument(
            refined(ProtocolText.parse(file)),
            refined(ProtocolOffset.parse(start)),
            QueryCallableReferenceReasonDocument.FunctionValue,
        )

    private fun <Value> refined(value: Refinement<Value, *>): Value =
        when (value) {
            is Refinement.Refined -> value.value
            is Refinement.Rejected -> error(value.failure.toString())
        }
}

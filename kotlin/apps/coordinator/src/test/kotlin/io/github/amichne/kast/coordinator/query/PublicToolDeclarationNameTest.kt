package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ProtocolText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** A name that Kotlin source writes in backticks is a declaration name; a path, a signature or a pattern is not. */
class PublicToolDeclarationNameTest {
    @Test
    fun `a name that needs backticks in Kotlin keeps its spelling`() {
        for (name in
            listOf(
                "Order",
                "café",
                "does a thing",
                "404 is returned",
                "returns-404",
                "isn't valid, again",
                "fails (and retries)",
            )) {
            val admitted = DeclarationName.admit(text(name), PublicToolParameter.SOURCE_DECLARATION_NAME)
            assertEquals(name, (admitted as Refinement.Refined).value.text.value)
        }
    }

    @Test
    fun `a path, a signature, a pattern and a quoted spelling are no declaration name`() {
        for (raw in
            listOf(
                "demo.Order",
                "Order.does a thing",
                "run()",
                "run(Int, String)",
                "run(value: Int)",
                "List<Order>",
                "Order*",
                "* a thing",
                "`does a thing`",
                " does a thing",
                "does a thing ",
                "does\ta thing",
            )) {
            assertEquals(
                Refinement.Rejected(
                    PublicToolInputFailure.Parameter(
                        PublicToolParameter.SOURCE_DECLARATION_NAME,
                        PublicToolRule.SIMPLE_NAME,
                    )
                ),
                DeclarationName.admit(text(raw), PublicToolParameter.SOURCE_DECLARATION_NAME),
                raw,
            )
        }
    }

    private fun text(raw: String): ProtocolText = (ProtocolText.parse(raw) as Refinement.Refined).value
}

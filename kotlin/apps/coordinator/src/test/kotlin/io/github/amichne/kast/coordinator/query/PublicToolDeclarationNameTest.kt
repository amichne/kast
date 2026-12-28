package io.github.amichne.kast.coordinator.query

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ProtocolText
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/** Backticks make any name that Kotlin accepts a declaration name. Without them, a path or a signature is none. */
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
                "parse(x) is stable",
            )) {
            assertEquals(name, admitted(name))
        }
    }

    @Test
    fun `a name in backticks is the name between them`() {
        for (name in
            listOf(
                "Order",
                "does a thing",
                "run()",
                "run(Int, String)",
                "parse(x) keeps f(x)",
                "(edge) starts with a bracket",
                "'x' starts with an apostrophe",
                "-1 is rejected",
                "parse * keeps the star",
                "a \"quoted\" word stays",
                "a | b",
                " does a thing ",
            )) {
            assertEquals(name, admitted("`$name`"))
        }
    }

    @Test
    fun `a path, a signature and a pattern without backticks are no declaration name`() {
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
                "(edge) starts with a bracket",
                "`",
                "``",
                "` `",
                "`does a thing",
                "does a thing`",
                "`demo`.`Order`",
                "`demo.Order`",
                "`List<Order>`",
                "`does\ta thing`",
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

    private fun admitted(raw: String): String {
        val name = DeclarationName.admit(text(raw), PublicToolParameter.SOURCE_DECLARATION_NAME)
        return (name as Refinement.Refined).value.text.value
    }

    private fun text(raw: String): ProtocolText = (ProtocolText.parse(raw) as Refinement.Refined).value
}

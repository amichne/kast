package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Public contract 24 retired these spellings with no alias, so each one is a usage error. */
class PublicCliRetiredSpellingTest {
    @Test
    fun `retired flags and flag values are usage errors`() {
        val cases =
            listOf(
                listOf("query", "--name", "A", "--terminal", "trace"),
                listOf("query", "--name", "A", "--terminal=emit"),
                listOf("query", "--name", "A", "--then", "emit"),
                listOf("query", "--ref", "R", "--relation", "callers", "--relation-production-only"),
                listOf("query", "--ref", "R", "--relation", "callers", "--relation-exclude-generated"),
                listOf("query", "--ref", "R", "--relation", "callers", "--relation-sources", "production-only"),
                listOf("query", "--ref", "R", "--relation", "callers", "--relation-generated", "excluded"),
            )
        cases.forEach { assertTrue(parsePublicCliArguments(it) is Refinement.Rejected, it.toString()) }
    }
}

package io.github.amichne.kast.workspace.intellij.read

/** The `path` of each submodule in the [text] of a `.gitmodules` file, which has the syntax of a Git configuration. */
internal fun submodulePaths(text: String): List<String> =
    PATH_ENTRY.findAll(text).map { configurationValue(it.groupValues[1]) }.toList()

/**
 * A `path` key, also behind its section on one line, and the text of its value. The value ends before a comment or at
 * the end of the line, but not in quotes or after a backslash.
 */
private val PATH_ENTRY =
    Regex(
        """^[ \t]*(?:\[[^"\]\n]*(?:"(?:[^"\\\n]|\\.)*")?[ \t]*][ \t]*)?path[ \t]*=[ \t]*""" +
            """((?:"(?:[^"\\\n]++|\\\r?\n|\\.)*"|\\\r?\n|\\.|[^"\\#;\n]++)*)""",
        setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE),
    )

/** Git drops the quotes and the spaces at the end of a value. Quotes can also hold only a part of it. */
private fun configurationValue(raw: String): String =
    raw.trimEnd().replace(QUOTE_OR_ESCAPE) { ESCAPES[it.groupValues[1]] ?: it.groupValues[1] }

/** The group is empty for a quote, and for a backslash that continues the value on the next line. */
private val QUOTE_OR_ESCAPE = Regex("""\\\r?\n|\\(.)|"""")

private val ESCAPES = mapOf("n" to "\n", "t" to "\t", "b" to "\b")

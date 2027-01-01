package io.github.amichne.kast.workspace.intellij.read

/** The `path` of each submodule in the [text] of a `.gitmodules` file, which has the syntax of a Git configuration. */
internal fun submodulePaths(text: String): List<String> =
    text.lineSequence().mapNotNull { PATH_LINE.matchEntire(it) }.map { it.groupValues[1].unquoted() }.toList()

private val PATH_LINE = Regex("""\s*path\s*=\s*(.*?)\s*""", RegexOption.IGNORE_CASE)

/** Git quotes a value with a character that the syntax uses, and puts a backslash before a quote or a backslash. */
private fun String.unquoted(): String =
    if (length < 2 || !startsWith('"') || !endsWith('"')) this
    else substring(1, length - 1).replace(ESCAPED) { it.groupValues[1] }

private val ESCAPED = Regex("""\\(["\\])""")

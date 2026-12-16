package io.github.amichne.kast.cli.publicshell

/** The language whose lexical rules read one source file. */
internal enum class AffectedLanguage {
    KOTLIN,
    JAVA;

    companion object {
        /** The language of a source path, or null for a file that is neither Kotlin nor Java. */
        fun of(file: String): AffectedLanguage? =
            when {
                file.endsWith(".kt") || file.endsWith(".kts") -> KOTLIN
                file.endsWith(".java") -> JAVA
                else -> null
            }
    }
}

/**
 * One token outside comments, strings and character literals: a [word] (an identifier, keyword or number) or one mark.
 * [line] counts from 1. A backticked Kotlin name is a word without its backticks.
 */
internal data class AffectedToken(val text: String, val line: Int, val word: Boolean)

/**
 * Reads the tokens of one file. Text is never evidence of what a name means: these tokens only find the names that a
 * file can declare, and the compiler decides what each use binds to.
 */
internal fun affectedTokens(text: String, language: AffectedLanguage): List<AffectedToken> =
    AffectedLexer(text, language).tokens()

private class AffectedLexer(private val text: String, private val language: AffectedLanguage) {
    private val tokens = mutableListOf<AffectedToken>()
    private var index = 0
    private var line = 1

    fun tokens(): List<AffectedToken> {
        while (index < text.length) step()
        return tokens
    }

    private fun step() {
        val character = text[index]
        when {
            character == '\n' -> newline()
            character.isWhitespace() -> index++
            text.startsWith("//", index) -> skipLine()
            text.startsWith("/*", index) -> skipComment()
            text.startsWith(TRIPLE_QUOTE, index) -> skipTripleQuoted()
            character == '"' -> skipQuoted()
            character == '\'' -> skipCharacter()
            character == '`' && language == AffectedLanguage.KOTLIN -> backticked()
            Character.isJavaIdentifierStart(character) || character.isDigit() -> word()
            text.startsWith("->", index) || text.startsWith("::", index) -> mark(2)
            else -> mark(1)
        }
    }

    private fun newline() {
        line++
        index++
    }

    private fun advance() {
        if (text[index] == '\n') line++
        index++
    }

    private fun mark(length: Int) {
        tokens += AffectedToken(text.substring(index, index + length), line, word = false)
        index += length
    }

    private fun word() {
        val start = index
        while (index < text.length && Character.isJavaIdentifierPart(text[index])) index++
        tokens += AffectedToken(text.substring(start, index), line, word = true)
    }

    private fun backticked() {
        val end = text.indexOf('`', index + 1).takeIf { it > 0 && '\n' !in text.substring(index, it) }
        if (end == null) return mark(1)
        tokens += AffectedToken(text.substring(index + 1, end), line, word = true)
        index = end + 1
    }

    private fun skipLine() {
        while (index < text.length && text[index] != '\n') index++
    }

    /** Kotlin nests block comments; Java ends one at the first close. */
    private fun skipComment() {
        var depth = 0
        while (index < text.length) {
            when {
                text.startsWith("/*", index) && (depth == 0 || language == AffectedLanguage.KOTLIN) -> {
                    depth++
                    index += 2
                }
                text.startsWith("*/", index) -> {
                    index += 2
                    if (--depth == 0) return
                }
                else -> advance()
            }
        }
    }

    /** A Kotlin raw string or a Java text block. It ends at its last run of quotes. */
    private fun skipTripleQuoted() {
        index += TRIPLE_QUOTE.length
        while (index < text.length) {
            when {
                text.startsWith(TRIPLE_QUOTE, index) -> {
                    while (index < text.length && text[index] == '"') index++
                    return
                }
                language == AffectedLanguage.JAVA && text[index] == '\\' -> index = minOf(index + 2, text.length)
                isTemplate() -> skipTemplate()
                else -> advance()
            }
        }
    }

    private fun skipQuoted() {
        index++
        while (index < text.length) {
            when {
                text[index] == '"' -> {
                    index++
                    return
                }
                text[index] == '\n' -> return
                text[index] == '\\' -> index = minOf(index + 2, text.length)
                isTemplate() -> skipTemplate()
                else -> index++
            }
        }
    }

    private fun isTemplate(): Boolean = language == AffectedLanguage.KOTLIN && text.startsWith("\${", index)

    /** A `${...}` template holds code, which may hold strings and braces of its own. */
    private fun skipTemplate() {
        index += 2
        var depth = 1
        while (index < text.length && depth > 0) {
            when {
                text.startsWith(TRIPLE_QUOTE, index) -> skipTripleQuoted()
                text[index] == '"' -> skipQuoted()
                else -> {
                    if (text[index] == '{') depth++
                    if (text[index] == '}') depth--
                    advance()
                }
            }
        }
    }

    /** A character literal is at most an escape and a few characters; anything else is one mark. */
    private fun skipCharacter() {
        val end = text.indexOf('\'', index + if (text.getOrNull(index + 1) == '\\') 3 else 2)
        if (end < 0 || end - index > MAX_CHARACTER_LITERAL || '\n' in text.substring(index, end)) return mark(1)
        index = end + 1
    }
}

private const val TRIPLE_QUOTE = "\"\"\""

/** `'A'` is the longest character literal. */
private const val MAX_CHARACTER_LITERAL = 7

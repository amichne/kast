package io.github.amichne.kast.symbol.intellij

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryWordFailure

/**
 * A name whose every word the word index holds, so that a file without one of them cannot declare it.
 *
 * The index splits a backtick identifier into words with `IdTableBuilding.scanWords` and omits a word longer than 100
 * characters. The search splits its text with `StringUtil.getWordsIn`. Both agree on ASCII words, and on where a
 * character that Java permits in no identifier ends a word. They disagree on `$` and on a letter outside the basic
 * plane, so a name with another identifier character is not admitted.
 */
@JvmInline
internal value class IntellijIndexedDeclarationName private constructor(val text: String) {
    companion object {
        private val asciiWord = Regex("[A-Za-z0-9_]+")

        fun parse(raw: String): Refinement<IntellijIndexedDeclarationName, SymbolDiscoveryWordFailure> {
            if (raw.isBlank()) return Refinement.Rejected(SymbolDiscoveryWordFailure.BLANK)
            // Source declares an unnamed companion object without this word.
            if (raw == "Companion") return Refinement.Rejected(SymbolDiscoveryWordFailure.UNSUPPORTED_GRAMMAR)
            val words = asciiWord.findAll(raw).map { it.value.length }.toList()
            val separators = asciiWord.replace(raw, "")
            return when {
                words.isEmpty() || separators.codePoints().anyMatch(Character::isJavaIdentifierPart) ->
                    Refinement.Rejected(SymbolDiscoveryWordFailure.UNSUPPORTED_GRAMMAR)
                words.any { it > MAX_INDEXED_WORD_LENGTH } -> Refinement.Rejected(SymbolDiscoveryWordFailure.TOO_LONG)
                else -> Refinement.Refined(IntellijIndexedDeclarationName(raw))
            }
        }
    }
}

private const val MAX_INDEXED_WORD_LENGTH = 100

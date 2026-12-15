package io.github.amichne.kast.cli.publicshell

/**
 * The other names that one Kotlin file gives a removed declaration. `import demo.old as renamed` makes each call of
 * `renamed()` a use of `old` that spells no spelling of it, so the errors at [names] are uses too. A type alias whose
 * type spells the name carries the use into files that need not spell it, so its uses are not all listed.
 */
internal class AffectedAliases(val names: Set<String>, val typeAlias: Boolean)

/** The import aliases and type aliases of [spellings] in a Kotlin [text]; a Java file has neither. */
internal fun affectedAliases(text: String, language: AffectedLanguage, spellings: Set<String>): AffectedAliases {
    if (language != AffectedLanguage.KOTLIN) return AffectedAliases(emptySet(), typeAlias = false)
    val tokens = affectedTokens(text, language)
    val names = mutableSetOf<String>()
    var typeAlias = false
    for ((at, token) in tokens.withIndex()) {
        when (token.text) {
            "as" -> importAlias(tokens, at, spellings)?.let(names::add)
            "typealias" -> typeAlias = typeAlias || aliasedType(tokens, at).any { it.text in spellings }
        }
    }
    return AffectedAliases(names, typeAlias)
}

/** The alias after `as` in `import a.b.NAME as ALIAS` where NAME is a spelling; null for a cast or another import. */
private fun importAlias(tokens: List<AffectedToken>, at: Int, spellings: Set<String>): String? {
    val alias = tokens.getOrNull(at + 1)?.takeIf { it.word } ?: return null
    val imported = tokens.getOrNull(at - 1)?.takeIf { it.word && it.text in spellings } ?: return null
    var start = at - 1
    while (tokens.getOrNull(start - 1)?.text == "." && tokens.getOrNull(start - 2)?.word == true) start -= 2
    val directive = tokens.getOrNull(start - 1)
    return alias.text.takeIf { directive?.text == "import" && directive.line == imported.line }
}

/** The tokens after `typealias NAME =` on the line of the type alias. */
private fun aliasedType(tokens: List<AffectedToken>, at: Int): List<AffectedToken> {
    val line = tokens[at].line
    return tokens.drop(at + 2).takeWhile { it.line == line }
}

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
    val names = tokens.indices.filter { tokens[it].text == "as" }.mapNotNull { importAlias(tokens, it, spellings) }
    // A type alias can name the removed declaration through an import alias, as `typealias Legacy = Renamed` does.
    val spelled = spellings + names
    val typeAlias =
        tokens.indices.any { tokens[it].text == "typealias" && aliasedType(tokens, it).any { t -> t.text in spelled } }
    return AffectedAliases(names.toSet(), typeAlias)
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

/**
 * The tokens of the type after `typealias NAME<T> =`. The type goes on to a later line while a bracket is open, after a
 * token that needs a type after it, or before a token that needs a type before it.
 */
private fun aliasedType(tokens: List<AffectedToken>, at: Int): List<AffectedToken> {
    val equals = (at + 1 until tokens.size).firstOrNull { tokens[it].text == "=" } ?: return emptyList()
    val type = mutableListOf<AffectedToken>()
    var depth = 0
    var previous = tokens[equals]
    for (token in tokens.drop(equals + 1)) {
        val continues =
            depth > 0 || token.line == previous.line || previous.text in typeContinues || token.text in typeResumes
        if (!continues) break
        depth += bracketDepth(token.text)
        type += token
        previous = token
    }
    return type
}

private fun bracketDepth(text: String): Int =
    when (text) {
        "<",
        "(" -> 1
        ">",
        ")" -> -1
        else -> 0
    }

/** The tokens after which a type goes on, as `=` in `typealias A =` and `->` in `(A) ->` do. */
private val typeContinues = setOf("=", ",", "->", ".", "<", "(", ":", "&")

/** The tokens before which a type goes on from the line above. */
private val typeResumes = setOf(".", "->", ",", ">", ")", "&", "?")

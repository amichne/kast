package io.github.amichne.kast.workspace.intellij.read

import io.github.amichne.kast.symbol.contract.SymbolDiscoveryContainment
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryPackageConstraint

/** The packages that the text of one unread file can declare. */
internal sealed interface UnreadPackages {
    /** The package of the file is one of [names]. An empty name is the root package. */
    data class OneOf(val names: Set<String>) : UnreadPackages

    /** The text does not give the package. */
    data object Unknown : UnreadPackages

    companion object {
        /**
         * Each name after the word `package` counts, also one in a comment or a string, so the real package is always
         * among the names. A comment inside the header hides the name, and Scala joins the names of several headers.
         */
        fun of(text: String, language: SourceLanguage): UnreadPackages =
            when (language) {
                SourceLanguage.KOTLIN,
                SourceLanguage.JAVA,
                SourceLanguage.GROOVY ->
                    if (HIDDEN_HEADER.containsMatchIn(text)) Unknown
                    else OneOf(HEADER.findAll(text).mapTo(linkedSetOf("")) { it.groupValues[1].asPackageName() })
                SourceLanguage.SCALA -> Unknown
            }
    }
}

/** Whether a file with these packages can be in the selected package. */
internal fun SymbolDiscoveryPackageConstraint.admits(packages: UnreadPackages): Boolean =
    when (packages) {
        UnreadPackages.Unknown -> true
        is UnreadPackages.OneOf -> packages.names.any(::selects)
    }

private fun SymbolDiscoveryPackageConstraint.selects(name: String): Boolean =
    when (containment) {
        SymbolDiscoveryContainment.DIRECT -> name == packageName.value
        SymbolDiscoveryContainment.DESCENDANTS -> name == packageName.value || name.startsWith("${packageName.value}.")
    }

private fun String.asPackageName(): String = filterNot { it == '`' || it.isWhitespace() }

private const val SEGMENT = """(?:`[^`\n]+`|[^\s.;`(){}\[\]/@"',:=]+)"""
private const val NAME = """$SEGMENT(?:\s*\.\s*$SEGMENT)*"""

/** The name is a lookahead, so a word `package` directly before the header does not hide the header. */
private val HEADER = Regex("""\bpackage(?=\s+($NAME))""")

/** A header with a comment before its name or beside one of its dots. */
private val HIDDEN_HEADER = Regex("""\bpackage\s*(?:\s$NAME\s*\.\s*)?/[*/]|\bpackage\s+$NAME\s*/\*[\s\S]*?\*/\s*\.""")

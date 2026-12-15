package io.github.amichne.kast.cli.publicshell

/** A property of a declaration that changes how its uses can be found once it is removed. */
internal enum class AffectedCensusTrait {
    /**
     * An operator: Kotlin calls it through syntax that does not spell its name. A Java method with an operator's name
     * is one too, since Kotlin calls a Java method through operator syntax when its signature fits.
     */
    OPERATOR,

    /** An override: once it is removed, its calls bind to the member it overrode, with no error. */
    OVERRIDE,

    /** A data class property: destructuring calls its component function, which no use spells. */
    DATA_COMPONENT,

    /** A JVM name annotation: Java calls the declaration by another name. */
    JVM_NAME,
}

/**
 * One name that a file declares, at the line of its name. A [local] declaration is in a body, a lambda, a parameter
 * list or an anonymous object, so only its own file can use it. An [unnamedCompanion] is a `companion object` with no
 * name, which the compiler lists as `Companion`; a type that its source names `Companion` is not one.
 */
internal data class AffectedCensusDeclaration(
    val name: String,
    val kind: AffectedKind,
    val line: Int,
    val local: Boolean,
    val traits: Set<AffectedCensusTrait>,
    val unnamedCompanion: Boolean = false,
)

/**
 * The declarations of one file, read from its tokens. A census never proves a use: it names the declarations a diff can
 * remove, and the compiler then checks each use of those names.
 */
internal fun affectedCensus(text: String, language: AffectedLanguage): List<AffectedCensusDeclaration> {
    val tokens = affectedTokens(text, language)
    return when (language) {
        AffectedLanguage.KOTLIN -> AffectedKotlinCensus(tokens).read()
        AffectedLanguage.JAVA -> AffectedJavaCensus(tokens).read()
    }
}

/** One open bracket of a file, and what its declarations are. */
internal sealed interface CensusFrame {
    /** A class, interface or object body. A named body's members are visible outside it. */
    class Body(val name: String?, enum: Boolean) : CensusFrame {
        /** True from the open brace of an enum body to its first semicolon. */
        var entries = enum

        /** True where the next word of an enum body is an entry: after the brace and after each comma. */
        var entryExpected = enum
    }

    /** The primary constructor or record parameters of a type. */
    class Parameters(val data: Boolean) : CensusFrame

    /** Any other brace: a function body, a lambda or an initializer. Its declarations are local. */
    data object Block : CensusFrame

    /** Parentheses or brackets that are no type parameters. */
    data object Group : CensusFrame
}

/** A type header whose body brace and parameter list are still to come, at the frame depth of its keyword. */
internal class CensusPendingType(val name: String?, val enum: Boolean, val data: Boolean, val depth: Int) {
    var parameters = true
}

/** The bracket and type-header state that both languages read the same way. */
internal abstract class CensusReader(protected val tokens: List<AffectedToken>) {
    protected val frames = ArrayDeque<CensusFrame>()
    protected val found = mutableListOf<AffectedCensusDeclaration>()
    protected var pending: CensusPendingType? = null
    protected var index = 0

    fun read(): List<AffectedCensusDeclaration> {
        while (index < tokens.size) {
            val token = tokens[index]
            if (token.word) word(token) else mark(token.text)
            index++
        }
        return found
    }

    protected abstract fun word(token: AffectedToken)

    protected open fun mark(text: String) {
        when (text) {
            "{" -> open()
            "}" -> close()
            "(" -> parenthesis()
            "[" -> frames.addLast(CensusFrame.Group)
            ")",
            "]" ->
                if (frames.lastOrNull().let { it is CensusFrame.Group || it is CensusFrame.Parameters })
                    frames.removeLast()
            ";" -> endEntries()
            "," -> (frames.lastOrNull() as? CensusFrame.Body)?.let { if (it.entries) it.entryExpected = true }
        }
    }

    protected fun text(at: Int): String? = tokens.getOrNull(at)?.text

    protected fun pendingHere(): CensusPendingType? = pending?.takeIf { it.depth == frames.size }

    protected fun local(): Boolean = frames.any {
        it === CensusFrame.Block || it === CensusFrame.Group || (it is CensusFrame.Body && it.name == null)
    }

    protected fun declare(at: Int, kind: AffectedKind, traits: Set<AffectedCensusTrait>, local: Boolean = local()) {
        val token = tokens[at]
        found += AffectedCensusDeclaration(token.text, kind, token.line, local, traits)
    }

    private fun open() {
        val type = pendingHere()
        frames.addLast(if (type == null) CensusFrame.Block else CensusFrame.Body(type.name, type.enum))
        if (type != null) pending = null
        boundary()
    }

    private fun close() {
        if (pendingHere() != null) pending = null
        frames.removeLastOrNull()
        boundary()
    }

    private fun parenthesis() {
        val type = pendingHere()
        frames.addLast(if (type?.parameters == true) CensusFrame.Parameters(type.data) else CensusFrame.Group)
        type?.parameters = false
    }

    private fun endEntries() {
        boundary()
        if (pendingHere() != null) pending = null
        (frames.lastOrNull() as? CensusFrame.Body)?.let {
            it.entries = false
            it.entryExpected = false
        }
    }

    /** A word that an enum body expects as its next entry; it is then no longer expected. */
    protected fun takesEntry(previous: AffectedToken?): Boolean {
        val body = frames.lastOrNull() as? CensusFrame.Body ?: return false
        if (!body.entryExpected || previous?.text == "@" || previous?.text == ":") return false
        body.entryExpected = false
        return true
    }

    /** Ends the modifiers of one declaration. */
    protected abstract fun boundary()

    /** The index after the `>` that closes the `<` at [start], or the stop token where a type cannot continue. */
    protected fun afterAngles(start: Int): Int {
        var depth = 0
        var at = start
        while (at < tokens.size) {
            when (tokens[at].text) {
                "<" -> depth++
                ">" -> if (--depth == 0) return at + 1
                "{",
                "}",
                ";",
                "=" -> return at
            }
            at++
        }
        return at
    }

    /** The index after the `)` that closes the `(` at [start]. */
    protected fun afterGroup(start: Int): Int {
        var depth = 0
        var at = start
        while (at < tokens.size) {
            when (tokens[at].text) {
                "(" -> depth++
                ")" -> if (--depth == 0) return at + 1
            }
            at++
        }
        return at
    }
}

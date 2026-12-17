package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.publicshell.AffectedCensusUnread.UnreadSyntax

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
 * name, which the compiler lists as `Companion`; a type that its source names `Companion` is not one. [owner] is the
 * dotted path of the named types whose bodies or parameters hold the declaration, or null at the top of the file.
 */
internal data class AffectedCensusDeclaration(
    val name: String,
    val kind: AffectedKind,
    val line: Int,
    val local: Boolean,
    val traits: Set<AffectedCensusTrait>,
    val unnamedCompanion: Boolean = false,
    val owner: String? = null,
)

/**
 * One place where a census meets syntax that it does not read, at the line of the token where its grammar stops. The
 * census does not guess there, so a census with such a place is not proven to name every declaration.
 */
internal data class AffectedCensusUnread(val syntax: UnreadSyntax, val line: Int) {
    enum class UnreadSyntax {
        /** An `@` in a member position that starts no annotation the census reads. */
        ANNOTATION,

        /** An enum entry name that its arguments, its body, a comma, a semicolon or a closing brace does not follow. */
        ENUM_ENTRY,

        /** A `fun`, `val` or `var` in a member position whose declared name the census does not find. */
        DECLARATION,
    }
}

/** The declarations of one file, and each place where the census does not read the file's syntax. */
internal class AffectedCensus(val declarations: List<AffectedCensusDeclaration>, val unread: List<AffectedCensusUnread>)

/**
 * The declarations of one file, read from its tokens. A census never proves a use: it names the declarations a diff can
 * remove, and the compiler then checks each use of those names.
 */
internal fun affectedCensus(text: String, language: AffectedLanguage): AffectedCensus {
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

    /** The primary constructor or record parameters of the type [name]. */
    class Parameters(val name: String?, val data: Boolean) : CensusFrame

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
    private val unreadPlaces = mutableListOf<AffectedCensusUnread>()
    protected var pending: CensusPendingType? = null
    protected var index = 0

    fun read(): AffectedCensus {
        while (index < tokens.size) {
            val token = tokens[index]
            when {
                token.word -> word(token)
                // `@interface` declares a Java annotation type.
                token.text == "@" && text(index + 1) != "interface" -> annotation()
                else -> mark(token.text)
            }
            index++
        }
        return AffectedCensus(found.toList(), unreadPlaces.toList())
    }

    protected abstract fun word(token: AffectedToken)

    /** The annotation from [start], its `@`, to [end], the index after it. */
    protected abstract fun annotated(start: Int, end: Int)

    /**
     * Reads the annotation at the current `@` whole, so that no name in it is read as a declaration. An `@` that starts
     * no annotation is a label or syntax that the census does not read. A label in a body is local, and a label after a
     * word and before `{`, as in `val handler = retry@ { 1 }`, labels a lambda before its block opens.
     */
    private fun annotation() {
        val end = annotationEnd(index)
        if (end == null) {
            if (!local() && !lambdaLabel()) unread(UnreadSyntax.ANNOTATION)
            return
        }
        annotated(index, end)
        index = end - 1
    }

    /** Whether the `@` at the current token labels a lambda: a word before it and `{` after it. */
    private fun lambdaLabel(): Boolean = tokens.getOrNull(index - 1)?.word == true && text(index + 1) == "{"

    protected open fun mark(text: String) {
        (frames.lastOrNull() as? CensusFrame.Body)?.let {
            if (it.entryExpected && text !in entryCloses) unread(UnreadSyntax.ENUM_ENTRY)
        }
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

    /** Records that the census does not read the syntax at the current token. */
    protected fun unread(syntax: UnreadSyntax) {
        unreadPlaces += AffectedCensusUnread(syntax, tokens[index].line)
    }

    /** The dotted path of the named type bodies and parameter lists that hold the current token; null at the top. */
    protected fun owner(): String? =
        frames
            .mapNotNull {
                when (it) {
                    is CensusFrame.Body -> it.name
                    is CensusFrame.Parameters -> it.name
                    else -> null
                }
            }
            .takeIf { it.isNotEmpty() }
            ?.joinToString(".")

    protected fun declare(at: Int, kind: AffectedKind, traits: Set<AffectedCensusTrait>, local: Boolean = local()) {
        val token = tokens[at]
        found += AffectedCensusDeclaration(token.text, kind, token.line, local, traits, owner = owner())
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
        val frame = if (type?.parameters == true) CensusFrame.Parameters(type.name, type.data) else CensusFrame.Group
        frames.addLast(frame)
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

    /**
     * A word that an enum body expects as its next entry; it is then no longer expected. An entry is its annotations,
     * which [annotation] reads whole, its name, and then its arguments, its body, a comma, a semicolon or the closing
     * brace. Any other next token is syntax that the census does not read.
     */
    protected fun takesEntry(): Boolean {
        val body = frames.lastOrNull() as? CensusFrame.Body
        if (body == null || !body.entryExpected) return false
        body.entryExpected = false
        if (text(index + 1) !in entryFollows) unread(UnreadSyntax.ENUM_ENTRY)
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
    protected fun afterGroup(start: Int): Int = afterClose(start, "(", ")")

    /** The index after the `close` that closes the `open` at [start], or the end of the file. */
    private fun afterClose(start: Int, open: String, close: String): Int {
        var depth = 0
        var at = start
        while (at < tokens.size) {
            when (tokens[at].text) {
                open -> depth++
                close -> if (--depth == 0) return at + 1
            }
            at++
        }
        return at
    }

    /** The index of the last name of the qualified name at [start], as `JvmName` in `kotlin.jvm.JvmName`. */
    protected fun qualifiedEnd(start: Int): Int {
        var at = start
        while (text(at + 1) == "." && tokens.getOrNull(at + 2)?.word == true) at += 2
        return at
    }

    /**
     * The index after the annotation whose `@` is at [at]: `@a.B`, `@a.B(...)`, `@target:B` or `@[A B(...)]`. Null
     * where the `@` starts no annotation, as a label such as `outer@{` does not.
     */
    protected fun annotationEnd(at: Int): Int? {
        val name = if (text(at + 2) == ":" && annotationName(at + 1)) at + 3 else at + 1
        return when {
            text(name) == "[" -> afterClose(name, "[", "]")
            !annotationName(name) -> null
            text(qualifiedEnd(name) + 1) == "(" -> afterGroup(qualifiedEnd(name) + 1)
            else -> qualifiedEnd(name) + 1
        }
    }

    /** A name can open an annotation unless it is a number or a keyword that starts a declaration. */
    private fun annotationName(at: Int): Boolean =
        tokens.getOrNull(at)?.let { it.word && !it.text.first().isDigit() && it.text !in declarationKeywords } == true

    private companion object {
        /** The tokens that can follow the name of an enum entry. */
        val entryFollows = setOf("(", "{", ",", ";", "}")

        /** The marks that can stand where an enum body expects its next entry. */
        val entryCloses = setOf(";", "}")

        val declarationKeywords = setOf("fun", "val", "var", "class", "interface", "object", "typealias", "enum")
    }
}

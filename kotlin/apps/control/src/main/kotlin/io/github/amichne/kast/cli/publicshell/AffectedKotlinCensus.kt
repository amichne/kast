package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.publicshell.AffectedCensusUnread.UnreadSyntax

/**
 * The declarations of a Kotlin file. A declaration in a body, a lambda, an argument list or an anonymous object is
 * local. A modifier counts from the previous brace, semicolon or declaration: a soft keyword that is read as one by
 * mistake only adds a trait, and each trait only qualifies the answer.
 */
internal class AffectedKotlinCensus(tokens: List<AffectedToken>) : CensusReader(tokens) {
    private val traits = mutableSetOf<AffectedCensusTrait>()
    private var data = false
    private var enum = false
    private var companion = false

    /** The names that spell `JvmName` in this file, and the tokens of the imports and type aliases that give them. */
    private val jvmNames = jvmNameAliases()

    override fun word(token: AffectedToken) {
        val previous = tokens.getOrNull(index - 1)
        if (takesEntry()) return declare(index, AffectedKind.ENUM_ENTRY, traits.toSet())
        // A `JvmName` outside an annotation and outside the imports and type aliases that name it qualifies what
        // follows.
        if (token.text in jvmNames.names && index !in jvmNames.sites)
            jvmName(if (text(index + 1) == "(") afterGroup(index + 1) else index + 1)
        when (token.text) {
            "override" -> traits += AffectedCensusTrait.OVERRIDE
            "operator" -> traits += AffectedCensusTrait.OPERATOR
            "data" -> data = true
            "enum" -> enum = true
            "companion" -> companion = true
            "fun" -> function()
            "val",
            "var" -> property()
            "class",
            "interface" -> if (previous?.text != "::") type(index + 1)
            "object" -> objectType()
            "typealias" -> typeAlias()
            "constructor" -> constructor()
            "init" -> endPending()
        }
    }

    override fun boundary() {
        traits.clear()
        data = false
        enum = false
        companion = false
    }

    override fun mark(text: String) {
        super.mark(text)
        // A supertype list follows the parameters, so a call there is no parameter list.
        if (text == ":") pendingHere()?.parameters = false
        if (text == "=") boundary()
    }

    /**
     * `JvmName` in any annotation form: `@JvmName`, `@get:JvmName`, `@kotlin.jvm.JvmName` or `@[JvmName(...)]`, or
     * through a name that [jvmNames] holds, as `@Renamed` after `import kotlin.jvm.JvmName as Renamed`.
     */
    override fun annotated(start: Int, end: Int) {
        if ((start until end).any { tokens[it].word && tokens[it].text in jvmNames.names }) jvmName(end)
    }

    /**
     * `JvmName`, each import alias of it and each type alias of it in this file, read until no new name is found, as a
     * type alias can name an import alias. The other files of the workspace are not read here.
     */
    private fun jvmNameAliases(): JvmNameAliases {
        val names = mutableSetOf(JVM_NAME)
        val sites = mutableSetOf<Int>()
        do {
            val known = names.size
            for (at in tokens.indices) {
                when (tokens[at].text) {
                    "import" -> importSite(at, names, sites)
                    "typealias" -> typeAliasSite(at, names, sites)
                }
            }
        } while (names.size > known)
        return JvmNameAliases(names, sites)
    }

    /** `import a.b.JvmName` or `import a.b.JvmName as Alias`, where the imported name is in [names]. */
    private fun importSite(at: Int, names: MutableSet<String>, sites: MutableSet<Int>) {
        val last = qualifiedEnd(at + 1)
        if (tokens.getOrNull(last)?.word != true || text(last) !in names) return
        sites += at..last
        if (text(last + 1) == "as" && tokens.getOrNull(last + 2)?.word == true) {
            names += tokens[last + 2].text
            sites += (last + 1)..(last + 2)
        }
    }

    /** `typealias Alias = a.b.JvmName`, a qualified name in [names] that ends its line. */
    private fun typeAliasSite(at: Int, names: MutableSet<String>, sites: MutableSet<Int>) {
        val alias = at + 1
        val target = at + ALIAS_TARGET
        if (!word(alias) || text(alias + 1) != "=" || !word(target)) return
        val last = qualifiedEnd(target)
        if (text(last) !in names || !endsType(last)) return
        names += tokens[alias].text
        sites += alias..last
    }

    private fun word(at: Int): Boolean = tokens.getOrNull(at)?.word == true

    /** Whether the type ends at [last]: the file ends, a semicolon follows, or the next token is on a later line. */
    private fun endsType(last: Int): Boolean {
        val next = tokens.getOrNull(last + 1)
        return next == null || next.text == ";" || next.line != tokens[last].line
    }

    /**
     * A `JvmName` on an accessor renames the property declared before it; any other qualifies what follows. [after] is
     * the index after the annotation.
     */
    private fun jvmName(after: Int) {
        val property = found.indexOfLast { it.kind == AffectedKind.PROPERTY && it.local == local() }
        if (!onAccessor(after) || property < 0) {
            traits += AffectedCensusTrait.JVM_NAME
            return
        }
        val declaration = found[property]
        found[property] = declaration.copy(traits = declaration.traits + AffectedCensusTrait.JVM_NAME)
    }

    /** Whether an annotation that ends before [after] is on a `get` or `set`, past modifiers and annotations. */
    private fun onAccessor(after: Int): Boolean {
        var at: Int? = after
        while (at != null && (text(at) == "@" || text(at) in accessorModifiers)) at =
            if (text(at) == "@") annotationEnd(at) else at + 1
        return at != null && text(at) in accessors
    }

    /** A function name is followed by its parameters. A member `fun` that names no function is not read. */
    private fun function() {
        endPending()
        val name = receiverName(index + 1)
        if (name != null && text(name + 1) == "(") declared(name, AffectedKind.FUNCTION)
        else if (!local() && !unnamedFunction(name)) unread(UnreadSyntax.DECLARATION)
    }

    /** `fun interface` declares a type, and `fun (` or `fun Int.(` starts an anonymous function. */
    private fun unnamedFunction(name: Int?): Boolean =
        if (name == null) text(index + 1) == "("
        else text(name) == "interface" || (text(name + 1) == "." && text(name + 2) == "(")

    private fun property() {
        val inParameters = frames.lastOrNull() is CensusFrame.Parameters
        if (!inParameters) endPending()
        if (text(index + 1) == "(" && !receiverGroup(index + 1)) return destructuring(index + 1)
        val name = receiverName(index + 1)
        if (name == null) {
            if (!local()) unread(UnreadSyntax.DECLARATION)
            return
        }
        val parameters = frames.lastOrNull() as? CensusFrame.Parameters
        if (parameters?.data == true) traits += AffectedCensusTrait.DATA_COMPONENT
        declared(name, AffectedKind.PROPERTY)
    }

    /** Each name of `val (a, b: T, _)`, which is always local. */
    private fun destructuring(open: Int) {
        val end = afterGroup(open) - 1
        for (at in open + 1 until end) {
            val token = tokens[at]
            val named = token.word && token.text != "_"
            if (named && text(at - 1) in entryStarts) declare(at, AffectedKind.PROPERTY, emptySet(), local = true)
        }
        boundary()
    }

    /** Whether the group at [open] is a receiver type, as in `val (String).name`, and not a destructuring. */
    private fun receiverGroup(open: Int): Boolean {
        val after = afterGroup(open)
        return text(after) == "." || text(after) == "?" && text(after + 1) == "."
    }

    /**
     * The index of the declared name after `fun` or `val`: type parameters, then an optional receiver type such as
     * `List<T>?.` or `(String).`, then the name. Null where no name follows, as in `fun (` or `val (`.
     */
    private fun receiverName(start: Int): Int? {
        var at = start
        if (text(at) == "<") at = afterAngles(at)
        while (text(at) == "@") at = annotationEnd(at) ?: return null
        if (text(at) == "(") at = afterReceiverGroup(at) ?: return null
        var name: Int? = null
        while (tokens.getOrNull(at)?.word == true) {
            name = at
            at++
            if (text(at) == "<") at = afterAngles(at)
            if (text(at) == "?") at++
            if (text(at) != ".") break
            at++
        }
        return name
    }

    /**
     * The index after the receiver group at [open] and the token that ends it, or null where the group is no receiver,
     * as the parameters of an anonymous function are not.
     */
    private fun afterReceiverGroup(open: Int): Int? {
        var at = afterGroup(open)
        if (text(at) == "?") at++
        return when (text(at)) {
            // A function type receiver: `(A) -> B.name`.
            "->" -> at + 1
            // A parenthesized receiver: `(String).name` or `((A) -> B)?.name`.
            "." -> at + 1
            else -> null
        }
    }

    private fun type(at: Int) {
        val name = at.takeIf { tokens.getOrNull(it)?.word == true }
        pending = CensusPendingType(name?.let { text(it) }, enum, data, frames.size)
        if (name != null) declared(name, AffectedKind.CLASSLIKE) else boundary()
    }

    private fun objectType() {
        val next = tokens.getOrNull(index + 1)
        when {
            next?.word == true -> type(index + 1)
            // A companion object without a name is named Companion, as the compiler lists it.
            companion -> {
                pending = CensusPendingType(COMPANION, enum = false, data = false, depth = frames.size)
                found +=
                    AffectedCensusDeclaration(
                        COMPANION,
                        AffectedKind.CLASSLIKE,
                        tokens[index].line,
                        local(),
                        emptySet(),
                        unnamedCompanion = true,
                        owner = owner(),
                    )
                boundary()
            }
            else -> type(index + 1)
        }
    }

    private fun typeAlias() {
        endPending()
        val name = index + 1
        if (tokens.getOrNull(name)?.word == true) declared(name, AffectedKind.TYPE_ALIAS)
    }

    /** A secondary constructor takes the name of its class; the primary one opens the class's parameters. */
    private fun constructor() {
        if (pendingHere() != null) return
        val body = frames.lastOrNull() as? CensusFrame.Body ?: return
        val name = body.name ?: return
        if (text(index + 1) != "(") return
        found +=
            AffectedCensusDeclaration(
                name,
                AffectedKind.CONSTRUCTOR,
                tokens[index].line,
                local(),
                traits.toSet(),
                owner = owner(),
            )
        boundary()
    }

    private fun endPending() {
        if (pendingHere() != null) pending = null
    }

    private fun declared(at: Int, kind: AffectedKind) {
        declare(at, kind, traits.toSet())
        boundary()
    }

    /** The names that spell `JvmName`, and the token indices of the imports and type aliases that give them. */
    private class JvmNameAliases(val names: Set<String>, val sites: Set<Int>)

    private companion object {
        const val JVM_NAME = "JvmName"

        /** `typealias`, the alias and `=` precede the aliased type. */
        const val ALIAS_TARGET = 3
        const val COMPANION = "Companion"

        val accessors = setOf("get", "set")
        val accessorModifiers = setOf("private", "protected", "internal", "public", "inline", "external")

        /** A destructured name follows the open parenthesis or a comma. */
        val entryStarts = setOf("(", ",")
    }
}

package io.github.amichne.kast.cli.publicshell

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

    override fun word(token: AffectedToken) {
        val previous = tokens.getOrNull(index - 1)
        if (takesEntry(previous)) return declare(index, AffectedKind.ENUM_ENTRY, traits.toSet())
        // `JvmName` in any annotation form: `@JvmName`, `@get:JvmName`, `@kotlin.jvm.JvmName` or `@[JvmName(...)]`.
        if (token.text == JVM_NAME) jvmName()
        if (annotation(previous)) return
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

    /** A `JvmName` on an accessor renames the property declared before it; any other qualifies what follows. */
    private fun jvmName() {
        val property = found.indexOfLast { it.kind == AffectedKind.PROPERTY && it.local == local() }
        if (!onAccessor() || property < 0) {
            traits += AffectedCensusTrait.JVM_NAME
            return
        }
        val declaration = found[property]
        found[property] = declaration.copy(traits = declaration.traits + AffectedCensusTrait.JVM_NAME)
    }

    /** Whether the annotation named at the current token is on a `get` or `set`, past modifiers and annotations. */
    private fun onAccessor(): Boolean {
        var at = if (text(index + 1) == "(") afterGroup(index + 1) else index + 1
        while (true) {
            at =
                when {
                    text(at) == "@" -> afterAnnotation(at)
                    text(at) in accessorModifiers -> at + 1
                    else -> return text(at) in accessors
                }
        }
    }

    /** A word right after `@`, or after `@target:`, names an annotation. */
    private fun annotation(previous: AffectedToken?): Boolean =
        previous?.text == "@" || (previous?.text == ":" && text(index - TARGET_DISTANCE) == "@")

    private fun function() {
        endPending()
        // `fun interface` declares a type, and `fun (` an anonymous function: neither names a function here.
        val name = receiverName(index + 1) ?: return
        if (text(name + 1) != "(") return
        declared(name, AffectedKind.FUNCTION)
    }

    private fun property() {
        val inParameters = frames.lastOrNull() is CensusFrame.Parameters
        if (!inParameters) endPending()
        if (text(index + 1) == "(" && !receiverGroup(index + 1)) return destructuring(index + 1)
        val name = receiverName(index + 1) ?: return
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
        while (text(at) == "@") at = afterAnnotation(at)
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

    /** The index of the last name of the qualified name at [start], as `JvmName` in `kotlin.jvm.JvmName`. */
    private fun qualifiedEnd(start: Int): Int {
        var at = start
        while (text(at + 1) == "." && tokens.getOrNull(at + 2)?.word == true) at += 2
        return at
    }

    /** The index after the annotation at [at], as `@receiver:Ann("x")` or `@[A B]` before a receiver type. */
    private fun afterAnnotation(at: Int): Int {
        var name = at + 1
        if (text(name + 1) == ":") name += 2
        if (text(name) == "[") return afterBrackets(name)
        val after = qualifiedEnd(name) + 1
        return if (text(after) == "(") afterGroup(after) else after
    }

    private fun afterBrackets(open: Int): Int {
        var at = open
        while (at < tokens.size && text(at) != "]") at++
        return at + 1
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
        found += AffectedCensusDeclaration(name, AffectedKind.CONSTRUCTOR, tokens[index].line, local(), traits.toSet())
        boundary()
    }

    private fun endPending() {
        if (pendingHere() != null) pending = null
    }

    private fun declared(at: Int, kind: AffectedKind) {
        declare(at, kind, traits.toSet())
        boundary()
    }

    private companion object {
        const val JVM_NAME = "JvmName"

        /** `@`, a use-site target and `:` precede the annotation name. */
        const val TARGET_DISTANCE = 3
        const val COMPANION = "Companion"

        val accessors = setOf("get", "set")
        val accessorModifiers = setOf("private", "protected", "internal", "public", "inline", "external")

        /** A destructured name follows the open parenthesis or a comma. */
        val entryStarts = setOf("(", ",")
    }
}

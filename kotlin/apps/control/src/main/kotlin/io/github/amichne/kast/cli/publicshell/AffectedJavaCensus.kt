package io.github.amichne.kast.cli.publicshell

/**
 * The declarations of a Java file. Only a type body holds members: there, a name before `(` is a method or a
 * constructor, and a name before `=`, `;` or `,` is a field. An initializer is read up to the semicolon that ends it.
 */
internal class AffectedJavaCensus(tokens: List<AffectedToken>) : CensusReader(tokens) {
    private val traits = mutableSetOf<AffectedCensusTrait>()
    private var enum = false

    /** True from `=` at the top of a type body to the end of that field. */
    private var initializer = false

    override fun word(token: AffectedToken) {
        val previous = tokens.getOrNull(index - 1)
        if (takesEntry()) return declare(index, AffectedKind.ENUM_ENTRY, traits.toSet())
        // `.class` names a class object.
        if (previous?.text == ".") return
        when (token.text) {
            "enum" -> {
                enum = true
                type()
            }
            "class",
            "interface",
            "record" -> type()
            else -> member(token)
        }
    }

    override fun mark(text: String) {
        val top = frames.lastOrNull() is CensusFrame.Body
        super.mark(text)
        if (top && text == "=") initializer = true
        if (text == "," && frames.lastOrNull() is CensusFrame.Body) initializer = false
    }

    /** `@Override` or `@java.lang.Override`. */
    override fun annotated(start: Int, end: Int) {
        if (text(qualifiedEnd(start + 1)) == OVERRIDE) traits += AffectedCensusTrait.OVERRIDE
    }

    override fun boundary() {
        traits.clear()
        enum = false
        initializer = false
    }

    private fun type() {
        val name = index + 1
        if (tokens.getOrNull(name)?.word != true) return
        pending = CensusPendingType(text(name), enum, data = text(index) == "record", depth = frames.size)
        declare(name, AffectedKind.CLASSLIKE, traits.toSet())
        traits.clear()
        enum = false
        index = name
    }

    private fun member(token: AffectedToken) {
        val body = frames.lastOrNull() as? CensusFrame.Body ?: return record()
        if (initializer || body.name == null || token.text in statements) return
        val next = text(index + 1)
        val previous = tokens.getOrNull(index - 1)
        when {
            next == "(" && token.text == body.name && constructs(previous) -> constructor(body.name)
            next == "(" && typed(previous) -> {
                if (token.text in kotlinOperators) traits += AffectedCensusTrait.OPERATOR
                declare(index, AffectedKind.FUNCTION, traits.toSet())
            }
            text(afterDimensions(index + 1)) in fieldEnds && (typed(previous) || previous?.text == ",") ->
                declare(index, AffectedKind.PROPERTY, traits.toSet())
        }
    }

    /** The index after the array dimensions that a field name can carry, as `int gone[][];` does. */
    private fun afterDimensions(start: Int): Int {
        var at = start
        while (text(at) == "[" && text(at + 1) == "]") at += 2
        return at
    }

    /** A record component is a field that its accessor method reads. */
    private fun record() {
        val parameters = frames.lastOrNull() as? CensusFrame.Parameters ?: return
        if (!parameters.data) return
        val next = text(index + 1)
        if ((next == "," || next == ")") && typed(tokens.getOrNull(index - 1)))
            declare(index, AffectedKind.PROPERTY, emptySet())
    }

    private fun constructor(name: String) {
        found +=
            AffectedCensusDeclaration(
                name,
                AffectedKind.CONSTRUCTOR,
                tokens[index].line,
                local(),
                traits.toSet(),
                owner = owner(),
            )
    }

    /** A constructor follows an access modifier, an annotation, type parameters or the end of a member. */
    private fun constructs(previous: AffectedToken?): Boolean =
        previous == null || !previous.word || previous.text in accessModifiers

    /** A declared name follows its type: a type name, the end of its type arguments, or an array mark. */
    private fun typed(previous: AffectedToken?): Boolean =
        previous != null &&
            ((previous.word && previous.text !in statements) || previous.text == ">" || previous.text == "]")

    private companion object {
        const val OVERRIDE = "Override"

        /** The names Kotlin calls through operator syntax. */
        val kotlinOperators =
            setOf(
                "plus",
                "minus",
                "times",
                "div",
                "rem",
                "mod",
                "rangeTo",
                "rangeUntil",
                "unaryPlus",
                "unaryMinus",
                "not",
                "inc",
                "dec",
                "get",
                "set",
                "contains",
                "invoke",
                "compareTo",
                "equals",
                "iterator",
                "next",
                "hasNext",
                "getValue",
                "setValue",
                "provideDelegate",
                "plusAssign",
                "minusAssign",
                "timesAssign",
                "divAssign",
                "remAssign",
            ) + (1..COMPONENTS).map { "component$it" }

        const val COMPONENTS = 5
        val fieldEnds = setOf("=", ";", ",")
        val accessModifiers = setOf("public", "protected", "private")

        /** Words that precede `(` in a statement or an expression, never in a declaration. */
        val statements =
            setOf(
                "if",
                "while",
                "for",
                "switch",
                "catch",
                "synchronized",
                "return",
                "new",
                "throw",
                "else",
                "try",
                "do",
                "case",
                "assert",
                "super",
                "this",
                "throws",
                "default",
                "extends",
                "implements",
                "permits",
            )
    }
}

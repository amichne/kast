package io.github.amichne.kast.symbol.contract

internal const val DEFINITELY_NOT_NULL_MARK = "&Any"

/** A limit on nested types, so that text from a file cannot exhaust the stack. */
private const val MAX_DEPTH = 64

/**
 * Reads the text of one overload. A space follows only `vararg`, `in` and `out`.
 *
 * ```
 * function      = [typeParameters] [contexts] [receiver] "(" [parameter {"," parameter}] ")" [":" type]
 * property      = [typeParameters] [contexts] [receiver] [":" type]
 * typeParameters = "<" typeParameter {"," typeParameter} ">"
 * typeParameter = name [":" type {"&" type}]
 * contexts      = "context[" type {"," type} "]"
 * receiver      = "[" type "]"
 * parameter     = ["vararg "] type
 * type          = name ["?" | "!" | "&Any"]
 *               | class ["<" argument {"," argument} ">"] ["?" | "!"]
 *               | "(" type ".." type ")"
 * class         = name "." name {"." name} | "." name
 * argument      = "*" | ["in " | "out "] type
 * name          = a plain identifier, or another name in backticks
 * ```
 */
internal class DeclarationOverloadSyntax(private val text: String) {
    private var position = 0

    fun isFunction(): Boolean = prefix() && parameters() && result() && atEnd()

    fun isProperty(): Boolean = prefix() && result() && atEnd()

    private fun prefix(): Boolean =
        optional("<") { separated(',', ::typeParameter) && take(">") } &&
            optional("context[") { separated(',') { type(0) } && take("]") } &&
            optional("[") { type(0) && take("]") }

    private fun parameters(): Boolean = take("(") && (take(")") || separated(',', ::parameter) && take(")"))

    private fun result(): Boolean = optional(":") { type(0) }

    private fun typeParameter(): Boolean = name() && optional(":") { separated('&') { type(0) } }

    private fun parameter(): Boolean = marked("vararg ") { type(0) }

    private fun type(depth: Int): Boolean =
        when {
            depth > MAX_DEPTH -> false
            take("(") -> type(depth + 1) && take("..") && type(depth + 1) && take(")")
            take(".") -> name() && classSuffix(depth)
            else -> name() && if (atClassPart()) classSuffix(depth) else typeParameterSuffix()
        }

    /** Whether a class name continues. Two dots separate the ends of a range instead. */
    private fun atClassPart(): Boolean = text.startsWith(".", position) && !text.startsWith("..", position)

    private fun classSuffix(depth: Int): Boolean {
        while (atClassPart()) if (!take(".") || !name()) return false
        val arguments = optional("<") { separated(',') { argument(depth + 1) } && take(">") }
        return arguments && nullMark()
    }

    private fun typeParameterSuffix(): Boolean = takeDefinitelyNotNull() || nullMark()

    /** `T:R&Any` and the second bound in `T:R&AnyOther` differ only in what follows. */
    private fun takeDefinitelyNotNull(): Boolean {
        val end = position + DEFINITELY_NOT_NULL_MARK.length
        val marked = text.startsWith(DEFINITELY_NOT_NULL_MARK, position) && text.getOrElse(end) { ',' } in TYPE_ENDS
        if (marked) position = end
        return marked
    }

    private fun nullMark(): Boolean = take("?") || take("!") || true

    private fun argument(depth: Int): Boolean = take("*") || marked("in ", "out ") { type(depth) }

    private fun name(): Boolean = if (take("`")) quotedName() else plainName()

    private fun quotedName(): Boolean {
        val end = text.indexOf('`', position)
        val quoted = if (end < 0) "" else text.substring(position, end)
        position = end + 1
        return isDeclarationName(quoted) && !isNameSegment(quoted)
    }

    private fun plainName(): Boolean {
        val start = position
        while (position < text.length && text[position].isNamePart()) position++
        return position > start && text[start].isNameStart()
    }

    private inline fun separated(separator: Char, item: () -> Boolean): Boolean {
        do if (!item()) return false while (take(separator.toString()))
        return true
    }

    /** Reads [rest] after one of [marks], or without one. */
    private inline fun marked(vararg marks: String, rest: () -> Boolean): Boolean =
        (marks.any(::take) || true) && rest()

    private inline fun optional(open: String, rest: () -> Boolean): Boolean = !take(open) || rest()

    private fun take(expected: String): Boolean {
        val present = text.startsWith(expected, position)
        if (present) position += expected.length
        return present
    }

    private fun atEnd(): Boolean = position == text.length

    private companion object {
        /** What can follow a complete type. */
        const val TYPE_ENDS = ",>])&."
    }
}

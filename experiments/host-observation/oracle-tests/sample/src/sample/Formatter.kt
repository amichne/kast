package sample

open class Base {
    fun inherited(text: String): String = text.trim()
}

class Formatter : Base() {
    fun format(text: String): String = text.uppercase()

    fun format(count: Int): String = "#" + count

    fun pad(text: String, width: Int = 8): String = text.padEnd(width)

    internal fun audit(text: String): String = "audit:" + text

    fun twice(text: String): String {
        val first = format(text)
        return wrap(first) + format(
            first,
        )
    }

    private fun secret(): Int = 42

    companion object {
        fun peek(formatter: Formatter): Int = formatter.secret()
    }
}

class Report {
    fun format(text: String): String = text.lowercase()
}

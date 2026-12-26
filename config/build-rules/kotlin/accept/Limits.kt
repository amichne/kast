package buildrulesprobe

class Limit private constructor(val value: Int) {
    companion object {
        fun parse(raw: Int): Parsed = if (raw > 0) Parsed.Accepted(Limit(raw)) else Parsed.Rejected
    }
}

class Millis private constructor(val value: Int) {
    companion object {
        val zero: Millis = Millis(0)
    }
}

sealed interface Parsed {
    class Accepted(val limit: Limit) : Parsed

    object Rejected : Parsed
}

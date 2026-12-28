package buildrulesprobe

sealed interface Coverage {
    object Exhaustive : Coverage

    object Incomplete : Coverage
}

fun coverage(subject: Any): Coverage =
    when (subject) {
        is Limit -> Coverage.Exhaustive
        else -> Coverage.Incomplete
    }

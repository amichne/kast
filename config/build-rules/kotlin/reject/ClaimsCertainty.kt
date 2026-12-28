package buildrulesprobe

fun claimed(subject: Any): Coverage =
    when (subject) {
        is Limit -> Coverage.Incomplete
        else -> Coverage.Exhaustive
    }

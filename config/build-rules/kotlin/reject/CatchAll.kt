package buildrulesprobe

fun hidden(parsed: Parsed): Int =
    when (parsed) {
        is Parsed.Accepted -> 1
        else -> 0
    }

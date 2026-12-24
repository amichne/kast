package buildrulesprobe

fun missing(parsed: Parsed): Int =
    when (parsed) {
        is Parsed.Accepted -> 1
    }

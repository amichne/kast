package buildrulesprobe

fun oneWayIn(): Parsed = Limit.parse(1)

fun take(limit: Limit): Int = limit.value

fun everyCaseNamed(parsed: Parsed): Int =
    when (parsed) {
        is Parsed.Accepted -> take(parsed.limit)
        Parsed.Rejected -> Millis.zero.value
    }

package buildrulesprobe

fun narrowed(parsed: Parsed): Limit = (parsed as Parsed.Accepted).limit

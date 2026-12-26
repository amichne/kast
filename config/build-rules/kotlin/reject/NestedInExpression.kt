package buildrulesprobe

fun nested(limit: Limit?): Int = take(limit ?: return 0)

package buildrulesprobe

fun discarded(limit: Limit?): Limit? {
    val known = limit ?: return null
    return known
}

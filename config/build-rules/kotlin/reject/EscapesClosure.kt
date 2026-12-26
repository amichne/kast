package buildrulesprobe

fun escaping(limits: List<Limit?>): Int {
    limits.forEach { it ?: return 0 }
    return 1
}

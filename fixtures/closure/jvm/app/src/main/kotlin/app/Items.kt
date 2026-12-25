package app

fun items(first: JavaItems, second: JavaItems): Int {
    for (item in first) consumeItem(item) //#kotlin-loop-items
    val same = first == second //#kotlin-equal-items
    val matched = when (first) { second -> 1; else -> 2 } //#kotlin-when-items
    return matched + if (same) 1 else 0
}

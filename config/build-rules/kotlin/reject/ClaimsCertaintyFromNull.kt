package buildrulesprobe

fun claimedFromNull(limit: Limit?): Coverage = limit?.let { Coverage.Incomplete } ?: Coverage.Exhaustive

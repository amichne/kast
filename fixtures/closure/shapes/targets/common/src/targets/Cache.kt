package targets

interface Cache { //#cache
    fun load(): Int //#cache-load

    fun clear() //#cache-clear
}

fun refresh(cache: Cache): Int { //#refresh
    cache.clear() //#common-clear
    return cache.load() //#common-load
}

package targets

class JvmCache : Cache { //#jvm-cache
    override fun load(): Int = 1 //#jvm-cache-load

    override fun clear() = Unit //#jvm-cache-clear
}

fun open(): Int = refresh(JvmCache()) //#jvm-refresh

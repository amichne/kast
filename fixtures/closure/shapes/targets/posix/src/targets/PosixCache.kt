package targets

class PosixCache : Cache {
    override fun load(): Int = 2

    override fun clear() = Unit
}

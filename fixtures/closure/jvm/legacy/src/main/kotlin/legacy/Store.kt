package legacy

interface Store { //#store
    fun save(value: Int): Int //#store-save

    fun close() {} //#store-close
}

class DiskStore : Store { //#disk
    override fun save(value: Int): Int = value //#disk-save
}

open class MemoryStore : Store { //#memory
    override fun save(value: Int): Int = -value //#memory-save
}

class AuditedStore : MemoryStore() { //#audited
    override fun save(value: Int): Int = super.save(value) //#audited-save
}

class CachedStore(store: Store) : Store by store //#cached

val temporary: Store = object : Store { //#temporary-object
    override fun save(value: Int): Int = 0 //#temporary-save
}

interface Unimplemented { //#unimplemented
    fun missing(): Int //#missing
}

fun saveThroughInterface(store: Store): Int = store.save(1) //#save-interface

fun saveThroughClass(store: DiskStore): Int = store.save(2) //#save-class

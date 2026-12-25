package plugins

import kotlinx.serialization.Serializable

annotation class Component

annotation class Persistent

@Component
class Service { //#service
    fun work(): Int = 1 //#work

    fun later(block: () -> Int): Int = block() //#later
}

class Proxy : Service() { //#proxy
    override fun work(): Int = 2 //#proxy-work

    private var saved: () -> Int = { 0 }

    override fun later(block: () -> Int): Int { //#proxy-later
        saved = block
        return 0
    }

    fun fire(): Int = saved()
}

fun postponed(): Int = 1 //#postponed

fun entry(service: Service): Int = service.later { postponed() } //#entry

@Persistent
class Entity(val id: Int) //#entity

@Serializable
class Payload(val id: Int) //#payload

fun serializer() = Payload.serializer() //#payload-serializer

package shared

actual fun platform(): String = "js" //#js-platform

fun onJs(): String = platform() + common() //#on-js

actual class Clock { //#js-clock
    actual fun now(): Int = 2 //#js-now

    actual val zone: String = "js" //#js-zone
}

actual class Slot actual constructor(size: Int) //#js-slot

actual interface Shape { //#js-shape
    actual fun area(): Int //#js-area
}

actual class Label { //#js-label
    actual fun text(): String = "js" //#js-text

    actual val status: String = "new" //#js-status

    actual fun pick(value: Int): String = "js" //#js-pick

    actual fun same(other: Label): Boolean = this === other //#js-same

    actual fun fill(values: Box<out Number>): String = "js" //#js-fill

    actual fun <T : Number> weigh(value: T): String = "js" //#js-weigh

    actual fun <T> keep(value: T): T = value //#js-keep

    context(count: Int)
    actual fun mark(): String = "js" //#js-mark

    actual override fun toString(): String = status //#js-spelled
}

actual class Port<A : Number, B : CharSequence> actual constructor() { //#js-port
    actual fun put(value: A): Int = 1 //#js-put
}

actual open class Hall actual constructor(size: Int) { //#js-hall
    actual constructor(size: String) : this(1) //#js-hall-text
}

class JsLobby : Hall(3) //#js-lobby

actual class Relay actual constructor() { //#js-relay
    actual fun send(): String = "js" //#js-send
}

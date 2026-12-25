package shared

expect fun platform(): String //#expect-platform

fun common(): Int = 1 //#common

fun describe(): String = platform() + common() //#describe

expect class Clock { //#expect-clock
    fun now(): Int //#expect-now

    val zone: String //#expect-zone
}

fun reads(clock: Clock): Int = clock.now() //#common-now

fun names(clock: Clock): String = clock.zone //#common-zone

expect class Slot(size: Int) //#expect-slot

fun slot(): Slot = Slot(1) //#common-slot

expect interface Shape { //#expect-shape
    fun area(): Int //#expect-area
}

fun measure(shape: Shape): Int = shape.area() //#common-area

class Square : Shape { //#square
    override fun area(): Int = 1 //#square-area
}

expect class Label { //#expect-label
    fun text(): String //#expect-text

    val status: String //#expect-status

    fun pick(value: Int): String //#expect-pick

    fun same(other: Label): Boolean //#expect-same

    fun fill(values: Box<out Number>): String //#expect-fill

    fun <T : Number> weigh(value: T): String //#expect-weigh

    fun <T> keep(value: T): T //#expect-keep

    context(count: Int)
    fun mark(): String //#expect-mark

    override fun toString(): String //#expect-spelled
}

fun prints(label: Label): String = label.text() //#common-text

fun states(label: Label): String = label.status //#common-status

fun spells(value: Any): String = value.toString() //#any-spelled

expect class Port<A : Number, B : CharSequence>() { //#expect-port
    fun put(value: A): Int //#expect-put
}

fun commonPort(): Port<Int, String> = Port() //#common-port

expect open class Hall(size: Int) { //#expect-hall
    constructor(size: String) //#expect-hall-text
}

class CommonHall : Hall(1) //#common-hall

fun commonHallText(): Hall = Hall("1") //#common-hall-text

class Box<T>(var value: T)

expect class Relay() { //#expect-relay
    fun send(): String //#expect-send
}

fun commonSends(relay: Relay): String = relay.send() //#common-send

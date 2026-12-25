package shared

actual fun platform(): String = "jvm" //#jvm-platform

fun onJvm(): String = platform() + common() //#on-jvm

actual class Clock { //#jvm-clock
    actual fun now(): Int = 1 //#jvm-now

    actual val zone: String = "jvm" //#jvm-zone

    override fun toString(): String = zone //#jvm-spelled
}

fun jvmReads(clock: Clock): Int = clock.now() //#jvm-reads

fun jvmSpells(clock: Clock): String = clock.toString() //#jvm-spells

actual class Slot actual constructor(size: Int) //#jvm-slot

actual interface Shape { //#jvm-shape
    actual fun area(): Int //#jvm-area
}

class Round : Shape { //#round
    override fun area(): Int = 2 //#round-area
}

class Printed { //#printed
    fun text(): String = "jvm" //#printed-text

    val status: String = "new" //#printed-status

    fun status(): String = status //#printed-status-call

    fun pick(value: Int): String = "jvm" //#printed-pick

    fun pick(value: Int?): String = "null" //#printed-pick-null

    fun same(other: Printed): Boolean = this === other //#printed-same

    fun fill(values: Box<out Number>): String = "out" //#printed-fill

    @JvmName("fillIn")
    fun fill(values: Box<in Number>): String = "in" //#printed-fill-in

    fun <T : Number> weigh(value: T): String = "number" //#printed-weigh

    fun <T : CharSequence> weigh(value: T): String = "text" //#printed-weigh-text

    fun <T> keep(value: T): T = value //#printed-keep

    context(count: Int)
    fun mark(): String = "count" //#printed-mark

    context(name: String)
    fun mark(): String = name //#printed-mark-name
}

fun jvmPicks(printed: Printed): String = printed.pick(1) //#jvm-pick

fun jvmPicksNull(printed: Printed): String = printed.pick(null) //#jvm-pick-null

fun jvmSame(printed: Printed): Boolean = printed.same(printed) //#jvm-same

fun jvmMarks(printed: Printed): String = with(1) { printed.mark() } //#jvm-mark

fun jvmMarksName(printed: Printed): String = with("a") { printed.mark() } //#jvm-mark-name

fun jvmStates(printed: Printed): String = printed.status //#jvm-status

fun jvmStatesCall(printed: Printed): String = printed.status() //#jvm-status-call

actual typealias Label = Printed //#jvm-label

class Entry<A : Number, B : CharSequence> { //#port-entry
    fun put(value: A): Int = 1 //#entry-put

    fun put(value: B): Int = 2 //#entry-put-right
}

actual typealias Port<A, B> = Entry<A, B> //#jvm-port

fun jvmPuts(entry: Entry<Int, String>): Int = entry.put(1) //#jvm-put

fun jvmPutsRight(entry: Entry<Int, String>): Int = entry.put("1") //#jvm-put-right

fun jvmPort(): Port<Int, String> = Port() //#jvm-port-made

fun jvmEntry(): Entry<Int, String> = Entry() //#jvm-entry-made

open class Room(size: Int) { //#room
    constructor(size: String) : this(1) //#room-text
}

actual typealias Hall = Room //#jvm-hall

class JvmHall : Hall(2) //#jvm-hall-child

class JvmRoom : Room("2") //#jvm-room-child

fun jvmHallText(): Hall = Hall("1") //#jvm-hall-text

fun jvmRoomMade(): Room = Room(1) //#jvm-room-made

typealias Chamber = Room //#chamber

class JvmChamber : Chamber(4) //#jvm-chamber-child

fun jvmChamber(): Chamber = Chamber(5) //#jvm-chamber-made

fun jvmFills(printed: Printed, box: Box<out Number>): String = printed.fill(box) //#jvm-fill

fun jvmFillsIn(printed: Printed, box: Box<in Number>): String = printed.fill(box) //#jvm-fill-in

open class Sender { //#sender
    fun send(): String = "sent" //#sender-send
}

class Transmitter : Sender() //#transmitter

actual typealias Relay = Transmitter //#jvm-relay

fun jvmSends(sender: Sender): String = sender.send() //#jvm-send

fun jvmRelays(relay: Transmitter): String = relay.send() //#jvm-relay-send

fun jvmWeighs(printed: Printed): String = printed.weigh(1) //#jvm-weigh

fun jvmWeighsText(printed: Printed): String = printed.weigh("1") //#jvm-weigh-text

fun jvmKeeps(printed: Printed): Int = printed.keep(1) //#jvm-keep

package shared

actual fun platform(): String = "jvm" //#jvm-platform

fun onJvm(): String = platform() + common() //#on-jvm

actual class Clock { //#jvm-clock
    actual fun now(): Int = 1 //#jvm-now

    actual val zone: String = "jvm" //#jvm-zone
}

fun jvmReads(clock: Clock): Int = clock.now() //#jvm-reads

actual class Slot actual constructor(size: Int) //#jvm-slot

actual interface Shape { //#jvm-shape
    actual fun area(): Int //#jvm-area
}

class Round : Shape { //#round
    override fun area(): Int = 2 //#round-area
}

class Printed { //#printed
    fun text(): String = "jvm" //#printed-text
}

actual typealias Label = Printed //#jvm-label

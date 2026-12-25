package app

import app.Signal.AMBER //#signal-amber-import

fun signalNumber(signal: Signal): Int = //#signal-number
    when (signal) {
        Signal.RED -> 1 //#signal-red-kotlin
        Signal.GREEN -> signal.hold(1) //#signal-green-kotlin
        AMBER -> 3 //#signal-amber-kotlin
    }

fun signalNames(): Int = Signal.values().size + Signal.valueOf("RED").ordinal + Signal.entries.size //#signal-names

fun intervalWidth(interval: Interval): Int = interval.upper - interval.lower() //#interval-width-kotlin

fun intervalBound(bounded: Bounded): Int = bounded.lower() //#bounded-lower-kotlin

fun intervalMade(): Interval = Interval(1, 2) //#interval-new-kotlin

fun intervalOnly(): Interval = Interval(3) //#interval-new-only-kotlin

val intervalLower = Interval::lower //#interval-lower-reference-kotlin

fun taggedContent(tagged: Interval.Tagged<String>): String = tagged.content + tagged.interval.lower //#tagged-content-kotlin

fun roundsCounted(rounds: Rounds): Int { //#rounds-counted-kotlin
    var count = 0
    for (round in rounds) count += round.length //#rounds-loop-kotlin
    return count
}

enum class Shade(val depth: Int) { //#shade
    LIGHT(1) { //#shade-light
        override fun mixed(): Int = depth //#shade-light-mixed
    },
    DARK(2); //#shade-dark

    open fun mixed(): Int = 0 //#shade-mixed
}

fun shadeMixed(): Int = Shade.LIGHT.mixed() //#shade-mixed-call

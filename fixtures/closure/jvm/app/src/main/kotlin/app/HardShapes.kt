package app

import legacy.Base
import legacy.Cursor
import legacy.Derived
import legacy.Meters
import legacy.Provider
import legacy.Registry
import legacy.Settings
import legacy.Settings.Companion.SIZE
import legacy.Settings.Companion.create
import legacy.Shelf
import legacy.Slot
import legacy.component1
import legacy.generic
import legacy.iterator
import legacy.namedForJava
import legacy.shout
import legacy.withDefault

fun kotlinInterop(settings: Settings): Int {
    settings.limit = 2 //#kotlin-set-limit
    settings.limit += 1 //#kotlin-add-limit
    settings.apply { limit++ } //#kotlin-inc-limit
    if (settings.isOpen) namedForJava() //#kotlin-named
    return withDefault(second = 1, first = 2) + create().limit + SIZE //#kotlin-default
}

fun operators(cursor: Cursor, other: Cursor): Int {
    Registry() //#use-registry-invoke
    Registry[1] = 2 //#use-registry-set
    for (item in Shelf()) consumeItem(item) //#use-shelf
    val negative = -cursor //#use-unary-minus
    val inverse = !cursor //#use-not
    cursor += 3 //#use-plus-assign
    val until = cursor..<other //#use-range-until
    val (one, two) = cursor //#use-components
    listOf(cursor).forEach { (first, _) -> consumeItem(first) } //#use-lambda-component
    return negative + until + one + two + if (inverse) 1 else 0
}

fun consumeItem(item: Int): Int = item //#consume-item

fun delegates(): Int {
    var provided by Provider() //#use-provider
    var slot by Slot() //#use-slot
    slot = 2 //#write-slot
    provided = 3
    return slot + provided //#read-slot
}

fun inheritance(base: Base, derived: Derived): Int = base.greet() + derived.greet() //#use-greet

fun titles(base: Base, derived: Derived): String = base.title + derived.title //#use-title

fun values(): Int = Meters(4).half() + generic(1) //#use-half

fun shoutAll(names: List<String>): List<String> = names.map(String::shout) //#use-shout

fun nullable(name: String?): String? = name?.shout() //#use-shout-safe

val topLevel: Int = namedForJava() //#top-level

class Initialized(val value: Int = namedForJava()) { //#default-argument
    private val copy: Int

    init {
        copy = namedForJava() //#init-block
    }

    val computed: Int
        get() = namedForJava() + copy //#getter
}

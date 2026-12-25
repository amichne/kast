@file:JvmName("InteropNames")

package legacy

import kotlin.properties.ReadWriteProperty
import kotlin.reflect.KProperty

@JvmName("renamedForJava")
fun namedForJava(): Int = 1 //#named-for-java

@JvmOverloads
fun withDefault(first: Int, second: Int = 2): Int = first + second //#with-default

class Settings {
    var limit: Int = 1 //#limit

    var isOpen: Boolean = false //#is-open

    companion object {
        @JvmStatic
        fun create(): Settings = Settings() //#create

        const val SIZE: Int = 3 //#size
    }
}

object Registry {
    operator fun invoke(): Int = 1 //#registry-invoke

    operator fun set(index: Int, value: Int) {} //#registry-set
}

class Cursor {
    operator fun hasNext(): Boolean = false //#has-next

    operator fun next(): Int = 1 //#next

    operator fun unaryMinus(): Int = -1 //#unary-minus

    operator fun not(): Boolean = false //#not

    operator fun plusAssign(value: Int) {} //#plus-assign

    operator fun rangeUntil(other: Cursor): Int = 0 //#range-until

    operator fun component2(): Int = 2 //#component-two
}

operator fun Cursor.component1(): Int = 1 //#component-extension

class Shelf

operator fun Shelf.iterator(): Cursor = Cursor() //#shelf-iterator

class Provider {
    operator fun provideDelegate(owner: Any?, property: KProperty<*>): ReadWriteProperty<Any?, Int> = //#provide-delegate
        object : ReadWriteProperty<Any?, Int> {
            override fun getValue(thisRef: Any?, property: KProperty<*>): Int = 1

            override fun setValue(thisRef: Any?, property: KProperty<*>, value: Int) {}
        }
}

class Slot {
    operator fun getValue(owner: Any?, property: KProperty<*>): Int = 1 //#slot-get

    operator fun setValue(owner: Any?, property: KProperty<*>, value: Int) {} //#slot-set
}

enum class Level { LOW, HIGH } //#level

abstract class Base {
    open fun greet(): Int = 1 //#base-greet

    abstract val title: String //#base-title
}

class Derived : Base() {
    override fun greet(): Int = super.greet() //#derived-greet

    override val title: String get() = "derived" //#derived-title
}

@JvmInline
value class Meters(val length: Int) { //#length
    fun half(): Int = length / 2 //#half
}

fun <T> generic(value: T): T = value //#generic

fun String.shout(): String = uppercase() //#shout

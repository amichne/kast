package legacy

import kotlin.reflect.KProperty

class Order

class Invoice

fun charge(): Int = 1 //#charge

fun refund(order: Order): Int = 1 //#refund-order

fun refund(invoice: Invoice): Int = 2 //#refund-invoice

fun orphan(): Int = 3 //#orphan

fun consume(value: Int): Int = value //#consume

fun stored(): Int = 4 //#stored

fun aliased(): Int = 5 //#aliased

fun mentioned(): Int = 6 //#mentioned

class Widget(val size: Int) { //#widget
    constructor() : this(0) //#widget-empty
}

typealias Gadget = Widget //#gadget

class Amount(val cents: Int) { //#amount
    operator fun plus(other: Amount): Amount = Amount(cents + other.cents) //#plus
    operator fun compareTo(other: Amount): Int = cents.compareTo(other.cents) //#compare-to
    operator fun contains(part: Int): Boolean = part <= cents //#contains
    operator fun get(index: Int): Int = index //#get
    operator fun invoke(): Int = cents //#invoke
    operator fun component1(): Int = cents //#component
    operator fun iterator(): Iterator<Int> = listOf(cents).iterator() //#iterator
    operator fun getValue(owner: Any?, property: KProperty<*>): Int = cents //#get-value
    operator fun inc(): Amount = Amount(cents + 1) //#inc
    infix fun with(other: Amount): Amount = other //#with
    operator fun rangeTo(other: Amount): Int = other.cents //#range-to
    override fun equals(other: Any?): Boolean = other is Amount && other.cents == cents //#equals
    override fun hashCode(): Int = cents
}

package app

import legacy.Amount
import legacy.Gadget
import legacy.Invoice
import legacy.Order
import legacy.Widget
import legacy.charge
import legacy.consume
import legacy.mentioned
import legacy.refund
import legacy.stored
import legacy.aliased as renamed

fun chargeOnce(): Int = charge() //#charge-once

fun chargeTwice(): Int { //#charge-twice
    val first = charge() //#charge-first
    return first + charge() //#charge-second
}

fun chargeInTemplate(): String = "total ${charge()}" //#charge-template

class Till { //#till
    fun open(): Int = charge() //#till-open
}

fun refundOrder(): Int = refund(Order()) //#calls-refund-order

fun refundInvoice(): Int = refund(Invoice()) //#calls-refund-invoice

fun consumeAll() = listOf(1).forEach(::consume) //#consume-all

fun keep(): (Int) -> Int = ::consume //#keep

fun keepStored(): () -> Int = ::stored //#keep-stored

fun callRenamed(): Int = renamed() //#calls-aliased

// mentioned() is only text in this line.
fun mention(): String = "mentioned() is only text here too" //#text-only

fun callMentioned(): Int = mentioned() //#calls-mentioned

fun buildWidget(): Widget = Widget(1) //#build-widget

fun buildGadget(): Widget = Gadget(2) //#build-gadget

fun buildEmpty(): Widget = Widget() //#build-empty

fun referGadget(): (Int) -> Widget = ::Gadget //#refer-gadget

fun conventions(left: Amount, right: Amount): Int {
    var moving = left
    val sum = left + right //#uses-plus
    moving += right //#uses-plus-assign
    val less = left < right //#uses-compare
    val inside = 1 in left //#uses-contains
    val at = left[3] //#uses-get
    val called = left() //#uses-invoke
    val (part) = left //#uses-component
    for (cent in left) consume(cent) //#uses-iterator
    val delegated by left //#uses-get-value
    moving++ //#uses-inc
    val joined = left with right //#uses-with
    val range = left..right //#uses-range
    val same = left == right //#uses-equals
    return if (less && inside && same) at + called + part + delegated + range else sum.cents + joined.cents
}

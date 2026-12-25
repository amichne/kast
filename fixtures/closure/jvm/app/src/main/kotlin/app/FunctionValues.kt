package app

import app.Quota as Allowance

/** Each value of this type calls the `invoke` that the function type declares. */
fun interface Stage : (Int) -> Int

typealias Step = (Int) -> Int

class Doubling : Stage {
    override fun invoke(value: Int): Int = value * 2 //#doubling-invoke
}

/** Every use names this object as a callee or a receiver. */
object Ceiling {
    operator fun invoke(value: Int): Stage = Stage { value } //#limit-invoke

    fun again(value: Int): Stage = this(value) //#limit-this

    fun named(value: Int): Stage = invoke(value) //#limit-named
}

/** Values that no call names have the type of this object. */
object Rate {
    operator fun invoke(value: Int): Int = value //#rate-invoke
}

object Quota {
    operator fun invoke(value: Int): Int = value //#quota-invoke
}

/** A generic extension in the body gives the object to a lambda. */
object Share {
    operator fun invoke(value: Int): Int = value //#share-invoke

    fun shared(): Int = let { it(1) } //#share-let
}

class Gate(val width: Int) {
    companion object {
        operator fun invoke(text: String): Gate = Gate(text.length) //#gate-invoke
    }
}

/** A bound reference to a generic extension holds the object. */
object Reference {
    operator fun invoke(value: Int): Int = value //#reference-invoke
}

fun referenced(): Reference = (Reference::also) { it(1) } //#reference-let

interface Passed

fun <T : Passed, R> T.pass(use: (T) -> R): R = use(this)

val <T : Passed> T.itself: T
    get() = this

/** A companion is an implicit receiver in its class. */
class Lane {
    companion object : Passed {
        operator fun invoke(value: Int): Int = value //#lane-invoke
    }

    fun passed(): Int = pass { it(1) } //#lane-pass
}

/** A companion is an implicit receiver in each subclass of its class. */
open class Track {
    companion object : Passed {
        operator fun invoke(value: Int): Int = value //#track-invoke
    }
}

class SideTrack : Track() {
    private val held = itself

    fun switched(): Int = held(2) //#track-held
}

typealias Barrier = Gate

val rate = Rate

fun Stage.before(next: Stage): Stage = Stage { next(this(it)) }

fun pipeline(first: Stage, second: Step, shift: Int.(Int) -> Int): Int = second(first(1)).shift(2) + first.invoke(3)

fun doubled(): Int = Doubling()(3) //#doubling-call

fun limits(): Int = Ceiling(3)(4) //#limit-call

fun chained(): Int = app.Ceiling(5).before(Ceiling.again(6))(7) //#limit-qualified

fun rates(): Int = rate(2) //#rate-value

fun applied(): Int = Rate.run { this(3) } //#rate-run

fun quotas(): Int = Allowance(4) //#quota-alias

fun gates(): Int = Gate(1).width + Gate("two").width //#gate-call

fun companions(): Int = Gate.Companion("three").width //#gate-companion

fun barriers(): Int = Barrier("four").width //#gate-typealias

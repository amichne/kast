package fixture.impact.mutation

data class Payload(val id: String)

fun original() = Payload("original")

fun replacement() = Payload("replacement")

fun subsequent() = Payload("subsequent")

fun alternative() = Payload("alternative")

fun consume(value: Payload) = Unit

fun direct() {
    /*<initial>*/ var value = original()
    /*</initial>*/
    consume(/*<A>*/ value /*</A>*/)
    /*<invocation>*/ run {
        /*<write>*/ value = replacement() /*</write>*/
    } /*</invocation>*/
    consume(/*<B>*/ value /*</B>*/)
}

fun overwritten() {
    /*<initial>*/ var value = original()
    /*</initial>*/
    /*<invocation>*/ run { /*<write>*/
        value = replacement() /*</write>*/
    } /*</invocation>*/
    consume(/*<A>*/ value /*</A>*/)
    /*<next>*/ value = subsequent() /*</next>*/
    consume(/*<B>*/ value /*</B>*/)
}

fun independent() {
    /*<initial>*/ var first = original()
    /*</initial>*/
    val second = subsequent()
    /*<invocation>*/ run { /*<write>*/
        first = replacement() /*</write>*/
    } /*</invocation>*/
    consume(/*<A>*/ first /*</A>*/)
    consume(/*<B>*/ second /*</B>*/)
}

fun sequential() {
    /*<initial>*/ var value = original()
    /*</initial>*/
    /*<invocation>*/ run { /*<write>*/
        value = replacement() /*</write>*/
    } /*</invocation>*/
    consume(/*<A>*/ value /*</A>*/)
    /*<second>*/ run { /*<next>*/
        value = subsequent() /*</next>*/
    } /*</second>*/
    consume(/*<B>*/ value /*</B>*/)
}

fun qualifiedRun() {
    /*<initial>*/ var value = original()
    /*</initial>*/
    /*<invocation>*/ kotlin.run { /*<write>*/
        value = replacement() /*</write>*/
    } /*</invocation>*/
    consume(/*<A>*/ value /*</A>*/)
}

fun receiverRun() {
    /*<initial>*/ var value = original()
    /*</initial>*/
    /*<invocation>*/ Unit.run { /*<write>*/
        value = replacement() /*</write>*/
    } /*</invocation>*/
    consume(/*<A>*/ value /*</A>*/)
}

fun usingLet() {
    /*<initial>*/ var value = original()
    /*</initial>*/
    /*<invocation>*/ Unit.let { /*<write>*/
        value = replacement() /*</write>*/
    } /*</invocation>*/
    consume(/*<A>*/ value /*</A>*/)
}

fun usingAlso() {
    /*<initial>*/ var value = original()
    /*</initial>*/
    /*<invocation>*/ Unit.also { /*<write>*/
        value = replacement() /*</write>*/
    } /*</invocation>*/
    consume(/*<A>*/ value /*</A>*/)
}

fun usingApply() {
    /*<initial>*/ var value = original()
    /*</initial>*/
    /*<invocation>*/ Unit.apply { /*<write>*/
        value = replacement() /*</write>*/
    } /*</invocation>*/
    consume(/*<A>*/ value /*</A>*/)
}

fun usingWith() {
    /*<initial>*/ var value = original()
    /*</initial>*/
    /*<invocation>*/ with(Unit) { /*<write>*/
        value = replacement() /*</write>*/
    } /*</invocation>*/
    consume(/*<A>*/ value /*</A>*/)
}

fun namedReceiver() {
    /*<initial>*/ var value = original()
    /*</initial>*/
    with(
        block = { /*<write>*/
            value = replacement() /*</write>*/
        },
        receiver = (/*<receiver>*/ value /*</receiver>*/),
    )
    consume(/*<after>*/ value /*</after>*/)
}

fun paged() {
    var value = original()
    /*<invocation>*/ run { /*<write>*/
        value = replacement() /*</write>*/
    } /*</invocation>*/
    consume(/*<A>*/ value /*</A>*/)
    consume(/*<B>*/ value /*</B>*/)
}

fun twoCalls() {
    var value = original()
    /*<first>*/ run { value = /*<left>*/ replacement() /*</left>*/ } /*</first>*/
    consume(/*<A>*/ value /*</A>*/)
    /*<second>*/ run { value = /*<right>*/ replacement() /*</right>*/ } /*</second>*/
    consume(/*<B>*/ value /*</B>*/)
}

fun argumentProducer(unit: Unit) = Payload("argument")

fun skippedProducer(skip: Boolean) {
    var value = original()
    run { value = argumentProducer(if (skip) return@run else Unit) }
    consume(/*<A>*/ value /*</A>*/)
}

fun conditional(enabled: Boolean) {
    var value = original()
    run { if (enabled) value = replacement() }
    consume(/*<A>*/ value /*</A>*/)
}

fun earlyReturn(skip: Boolean) {
    var value = original()
    run {
        if (skip) return@run
        value = replacement()
    }
    consume(/*<A>*/ value /*</A>*/)
}

fun unused() {
    var value = original()
    val replace = { value = replacement() }
    consume(/*<A>*/ value /*</A>*/)
}

interface Scheduler {
    fun submit(block: () -> Unit)
}

fun deferred(scheduler: Scheduler) {
    var value = original()
    scheduler.submit { value = replacement() }
    consume(/*<A>*/ value /*</A>*/)
}

fun shadowed() {
    var value = original()
    run {
        var value = replacement()
        consume(/*<A>*/ value /*</A>*/)
    }
    consume(/*<B>*/ value /*</B>*/)
}

fun repeated(count: Int) {
    var value = original()
    repeat(count) { value = replacement() }
    consume(/*<A>*/ value /*</A>*/)
}

class Box(var payload: Payload)

fun heap() {
    val box = Box(original())
    run { box.payload = replacement() }
    consume(/*<A>*/ box.payload /*</A>*/)
}

fun competing(scheduler: Scheduler) {
    var value = original()
    run { value = replacement() }
    scheduler.submit { value = subsequent() }
    consume(/*<A>*/ value /*</A>*/)
}

fun guardedCall(enabled: Boolean) {
    var value = original()
    if (enabled) run { value = replacement() }
    consume(/*<A>*/ value /*</A>*/)
}

fun safeCall(receiver: Unit?) {
    var value = original()
    receiver?.let { value = replacement() }
    consume(/*<A>*/ value /*</A>*/)
}

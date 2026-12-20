package fixture.impact.lookalike

import fixture.impact.mutation.consume
import fixture.impact.mutation.original
import fixture.impact.mutation.replacement

fun run(block: () -> Unit) = Unit

fun lookalike() {
    var value = original()
    run { value = replacement() }
    consume(/*<A>*/ value /*</A>*/)
}

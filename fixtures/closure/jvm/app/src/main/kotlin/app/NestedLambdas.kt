package app

/** Calls in a lambda that runs in place inside another lambda. The program keeps or returns the outer lambda. */
fun interface Relay {
    fun wrap(next: (Int) -> Int): (Int) -> Int
}

fun <T> inPlace(block: (Int) -> T): T = block(1)

fun <T> inPlaceTwice(block: (Int) -> T): T = inPlace { block(it) }

class Parcel(val weight: Int) {
    companion object {
        operator fun invoke(text: String): Parcel = Parcel(text.length) //#parcel-text
        operator fun invoke(left: String, right: String): Parcel = Parcel(left.length + right.length) //#parcel-pair
    }
}

fun oneRelayed(): Relay = Relay { next -> { value -> inPlace { next(Parcel("a").weight + value) } } } //#one-relayed

fun twiceRelayed(): Relay = Relay { next -> { value -> inPlaceTwice { next(Parcel("a", "b").weight + value) } } }

fun nestedReturnedStep(): Int = 1 //#nested-returned-step

fun nestedReturned(): (Int) -> Int = { value -> inPlace { value + nestedReturnedStep() } } //#nested-returned

fun nestedInnerStep(): Int = 1 //#nested-inner-step

fun nestedInner(): () -> () -> Int = { { inPlace { nestedInnerStep() } } } //#nested-inner

fun nestedLabeledStep(): Int = 1 //#nested-labeled-step

fun nestedLabeled(): () -> () -> Int = outer@{ return@outer { inPlace { nestedLabeledStep() } } } //#nested-labeled

fun nestedMemberStep(): Int = 1 //#nested-member-step

fun nestedMember(): Relay =
    object : Relay {
        override fun wrap(next: (Int) -> Int): (Int) -> Int =
            { value -> inPlace { next(value) + nestedMemberStep() } }
    }

fun nestedOperatorStep(): Int = 1 //#nested-operator-step

class NestedOperator {
    operator fun plus(value: Int): () -> Int = { inPlace { value + nestedOperatorStep() } }
}

val laterSteps: MutableList<() -> Int> = mutableListOf()

fun later(step: () -> Int) {
    val held = step
    laterSteps.add { held() }
}

fun laterStep(): Int = 1 //#later-step

fun addsLater() { //#adds-later
    later { laterStep() }
}

fun unreturnedStep(): Int = 1 //#unreturned-step

fun unreturned(): () -> Int = { inPlace { unreturnedStep() } }

fun nestedDirectStep(): Int = 1 //#nested-direct-step

fun nestedDirect(): Int = inPlaceTwice { it + inPlace { nestedDirectStep() } } //#nested-direct

fun runsNested(): Int {
    addsLater()
    return oneRelayed().wrap { it }(1) +
        twiceRelayed().wrap { it }(1) +
        nestedReturned()(1) +
        nestedInner()()() +
        nestedLabeled()()() +
        nestedMember().wrap { it }(1) +
        (NestedOperator() + 1)() +
        laterSteps.sumOf { it() } +
        nestedDirect()
}

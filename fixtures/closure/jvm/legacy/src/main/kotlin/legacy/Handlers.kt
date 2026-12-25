package legacy

class Handlers(val given: () -> Int) { //#given
    val stock: () -> Int = { 1 } //#stock

    val fresh: () -> Int get() = { 2 } //#fresh

    fun runAll(): Int = given() + stock() + fresh() //#run-all
}

val names: List<Int> = listOf(Amount(1)).map(Amount::cents) //#cents-reference

package fixture.baseline

fun main() {
    val ledger = Ledger()
    ledger.add(1)
    println(ledger.total())
}

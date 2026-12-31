package fixture.baseline

class Ledger {
    private val entries = mutableListOf<Int>()

    fun add(amount: Int) {
        entries += amount
    }

    fun total(): Int = entries.sum()
}

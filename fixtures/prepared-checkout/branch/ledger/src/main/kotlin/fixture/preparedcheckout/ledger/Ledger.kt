package fixture.preparedcheckout.ledger

class Ledger {
    private var balance: Long = 0

    fun record(amount: Long): Long {
        balance += amount
        return balance
    }

    fun total(): Long = balance
}

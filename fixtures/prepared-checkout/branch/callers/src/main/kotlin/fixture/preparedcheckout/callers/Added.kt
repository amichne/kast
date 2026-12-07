package fixture.preparedcheckout.callers

import fixture.preparedcheckout.ledger.Ledger

fun addedDeposit(ledger: Ledger): Long = ledger.record(3)

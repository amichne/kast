package fixture.preparedcheckout.callers

import fixture.preparedcheckout.ledger.Ledger

fun removedDeposit(ledger: Ledger): Long = ledger.record(2)

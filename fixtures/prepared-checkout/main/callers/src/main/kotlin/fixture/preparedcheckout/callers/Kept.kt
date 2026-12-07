package fixture.preparedcheckout.callers

import fixture.preparedcheckout.ledger.Ledger

fun keptDeposit(ledger: Ledger): Long = ledger.record(1)

package app

fun settle(source: Account, target: Account): Int = transfer(source, target) //#settle

fun chooseTransfer(): (Account, Account) -> Int = ::transfer //#choose-transfer

fun checkRule(rule: Rule): Boolean = rule.admits(1) //#check-rule

fun checkLimit(limit: Limit): Boolean = limit.admits(2) //#check-limit

fun closeAll(): Int = closing() //#close-all

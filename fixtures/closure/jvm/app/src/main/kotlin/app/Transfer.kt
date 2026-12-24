package app

class Account(val id: Int)

fun transfer(from: Account, to: Account): Int = from.id - to.id //#transfer

interface Rule {
    fun admits(value: Int): Boolean //#rule-admits
}

class Limit : Rule {
    override fun admits(value: Int): Boolean = value < 10 //#limit-admits
}

fun closing(): Int = 1 //#closing

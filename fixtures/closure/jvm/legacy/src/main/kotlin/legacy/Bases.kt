package legacy

/** Each class is constructed in every form that Kotlin and Java have. */
open class Plain //#plain-base

open class Sized(val size: Int = 0) //#sized-base

open class Written { //#written-base
    constructor()
}

class Chained(val size: Int) { //#chained
    constructor() : this(1) //#chained-this
}

fun chains(): Chained = Chained(2) //#chains

package app

class IntHull : Keel(1) //#hull-int

class TextHull : Keel("2") //#hull-text

class FinHull : Keel.Fin(3) //#hull-fin

class SecondaryHull : Keel {
    constructor() : super(4) //#hull-secondary
}

typealias AliasedKeel = Keel

class AliasedHull : AliasedKeel(5) //#hull-aliased

fun objectHull(): Any = object : Keel(6) {} //#hull-object

fun localHull(): Any {
    class Local : Keel(7) //#hull-local

    class LocalSecondary : Keel {
        constructor() : super(8) //#hull-local-secondary
    }
    return listOf(Local(), LocalSecondary())
}

fun referredHull(): (Int) -> Keel = ::Keel //#hull-referred

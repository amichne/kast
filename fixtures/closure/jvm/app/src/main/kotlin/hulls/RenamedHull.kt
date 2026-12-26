package hulls

import app.AliasedKeel as RenamedAlias
import app.Keel as Renamed

class RenamedHull : Renamed(9) //#hull-renamed

class RenamedSecondary : Renamed {
    constructor() : super(10) //#hull-renamed-secondary
}

fun renamedNew(): Any = Renamed(11) //#hull-renamed-new

fun renamedReferred(): (Int) -> Any = ::Renamed //#hull-renamed-referred

fun renamedObject(): Any = object : Renamed(12) {} //#hull-renamed-object

fun renamedAlias(): Any = RenamedAlias(13) //#hull-renamed-alias

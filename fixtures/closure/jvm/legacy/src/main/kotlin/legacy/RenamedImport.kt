package legacy

import kotlin.lazy as deferred

class Renamed {
    val renamed: Int by deferred { inRenamed() } //#renamed
}

fun inRenamed(): Int = 1 //#in-renamed

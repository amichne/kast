package legacy

interface Matcher { //#matcher
    fun match(): Int //#matcher-match
}

interface NamedMatcher : Matcher { //#named-matcher
    override fun match(): Int //#named-match
}

abstract class Handler : Matcher { //#handler
    abstract override fun match(): Int //#handler-match
}

sealed class Route : Handler() //#route

class PathRoute : Route() { //#path-route
    override fun match(): Int = 1 //#path-match
}

class Methods : NamedMatcher { //#methods
    override fun match(): Int = 2 //#methods-match
}

fun matchAny(matcher: Matcher): Int = matcher.match() //#match-any

fun matchHandler(handler: Handler): Int = handler.match() //#match-handler

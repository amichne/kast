package conventions.closedflow

/** What the name of a state says about the question that its type answers. */
internal enum class StateMeaning {
    /** The question has no answer: `Unproven`, `Incomplete`, `UNKNOWN`. */
    DOUBT,

    /** The operation did not finish: `Rejected`, `ReadFailure`, `STOPPED`. */
    REFUSAL,

    /** The answer is final: `Complete`, `CompilerProven`, `EXHAUSTIVE`. */
    CERTAINTY,

    /** The name alone does not tell. Beside a doubt, it is a definite answer: `NoMembers` beside `Unproven`. */
    OTHER,
}

internal fun meaningOf(name: SimpleName): StateMeaning {
    val words = name.words()
    val final = words.last() in CERTAIN_ENDINGS
    return when {
        words.singleOrNull() in DOUBTS -> StateMeaning.DOUBT
        final && words.first() == "not" -> StateMeaning.DOUBT
        final -> StateMeaning.CERTAINTY
        words.last() in REFUSAL_ENDINGS -> StateMeaning.REFUSAL
        else -> StateMeaning.OTHER
    }
}

/**
 * Whole names only. In a list of error codes, `VERSION_UNSUPPORTED` is one definite answer beside others, and a
 * fallback to another code claims nothing.
 */
private val DOUBTS =
    setOf(
        "ambiguous",
        "incomplete",
        "inconclusive",
        "indeterminate",
        "open",
        "partial",
        "qualified",
        "unavailable",
        "unbounded",
        "unconfirmed",
        "undecided",
        "undetermined",
        "unknown",
        "unobserved",
        "unproven",
        "unresolved",
        "unsupported",
        "unverified",
    )

private val CERTAIN_ENDINGS = setOf("complete", "completed", "confirmed", "exhaustive", "proven", "verified")

private val REFUSAL_ENDINGS =
    setOf(
        "blocked",
        "declined",
        "exceeded",
        "failed",
        "failure",
        "invalid",
        "pending",
        "refused",
        "rejected",
        "rejection",
        "stopped",
    )

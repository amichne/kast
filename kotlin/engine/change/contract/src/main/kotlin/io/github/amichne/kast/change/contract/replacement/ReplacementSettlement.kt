package io.github.amichne.kast.change.contract.replacement

/** One call and the spelling that the next check reads. */
data class ReplacementAttempt(val call: EligibleCall, val spelling: ReplacementSpelling) {
    val rewrite: CallRewrite
        get() = CallRewrite(call.observed.expression, call.pieces(spelling))
}

/** What the compiler says about one name of the new call. */
enum class NameBinding {
    /** The name selects the declaration of the recipe. */
    INTENDED,
    /** The name selects another declaration. */
    OTHER,
    UNRESOLVED,
}

/** What the compiler says about one changed call in the text with every change of the file. */
sealed interface AttemptObservation {
    /** At least one name is not [NameBinding.INTENDED], so no other fact about the call has a meaning. */
    data class Names(val function: NameBinding, val constructors: NameBinding) : AttemptObservation

    /** Each name is right, but the call or its surroundings fail the check that [detail] names. */
    data class Failed(val detail: ResidueDetail) : AttemptObservation

    data object Verified : AttemptObservation
}

/** Reads the file with every attempt applied, in memory. It gives one observation for each attempt, in order. */
fun interface ReplacementCheck {
    fun observe(attempts: List<ReplacementAttempt>): List<AttemptObservation>
}

data class FailedReplacement(val call: EligibleCall, val detail: ResidueDetail)

/** The changes of one file that pass every check together, and the calls that fail one. */
data class SettledReplacements(val verified: List<ReplacementAttempt>, val failed: List<FailedReplacement>)

/**
 * Finds the changes of one file that the compiler accepts together.
 *
 * Each round checks the whole file. A name that selects another declaration gets its qualified spelling, and a call
 * that fails any other check leaves the set. The result is the set that the last round accepts without an exception, so
 * no accepted change depends on one that left. A file that needs more than [MAXIMUM_ROUNDS] rounds keeps each call.
 */
fun ReplacementCheck.settle(calls: List<EligibleCall>): SettledReplacements =
    settle(calls.map { ReplacementAttempt(it, it.first) }, emptyList(), MAXIMUM_ROUNDS)

private tailrec fun ReplacementCheck.settle(
    attempts: List<ReplacementAttempt>,
    failed: List<FailedReplacement>,
    remainingRounds: Int,
): SettledReplacements {
    if (remainingRounds == 0) {
        return SettledReplacements(
            verified = emptyList(),
            failed = failed + attempts.map { FailedReplacement(it.call, ResidueDetail.NOT_SETTLED) },
        )
    }
    val next = attempts.zip(observe(attempts)) { attempt, observation -> attempt.next(observation) }
    if (next.all { it is NextAttempt.Accepted }) return SettledReplacements(attempts, failed)
    return settle(
        attempts =
            next.mapNotNull { step ->
                when (step) {
                    is NextAttempt.Accepted -> step.attempt
                    is NextAttempt.Changed -> step.attempt
                    is NextAttempt.Left -> null
                }
            },
        failed = failed + next.filterIsInstance<NextAttempt.Left>().map { it.failure },
        remainingRounds = remainingRounds - 1,
    )
}

private sealed interface NextAttempt {
    data class Accepted(val attempt: ReplacementAttempt) : NextAttempt

    data class Changed(val attempt: ReplacementAttempt) : NextAttempt

    data class Left(val failure: FailedReplacement) : NextAttempt
}

private fun ReplacementAttempt.next(observation: AttemptObservation): NextAttempt =
    when (observation) {
        AttemptObservation.Verified -> NextAttempt.Accepted(this)
        is AttemptObservation.Failed -> NextAttempt.Left(FailedReplacement(call, observation.detail))
        // A wrong constructor can also make the function unresolved, so its name changes first.
        is AttemptObservation.Names ->
            when (observation.constructors) {
                NameBinding.INTENDED ->
                    qualify(observation.function, spelling.function, spelling.copy(function = NameSpelling.QUALIFIED))
                NameBinding.OTHER,
                NameBinding.UNRESOLVED ->
                    qualify(
                        observation.constructors,
                        spelling.constructors,
                        spelling.copy(constructors = NameSpelling.QUALIFIED),
                    )
            }
    }

private fun ReplacementAttempt.qualify(
    binding: NameBinding,
    current: NameSpelling,
    qualified: ReplacementSpelling,
): NextAttempt =
    when (current) {
        NameSpelling.SHORT -> NextAttempt.Changed(copy(spelling = qualified))
        NameSpelling.QUALIFIED ->
            NextAttempt.Left(
                FailedReplacement(
                    call,
                    when (binding) {
                        NameBinding.OTHER -> ResidueDetail.NAME_CAPTURED
                        NameBinding.INTENDED,
                        NameBinding.UNRESOLVED -> ResidueDetail.REPLACEMENT_UNRESOLVED
                    },
                )
            )
    }

private const val MAXIMUM_ROUNDS = 24

package io.github.amichne.kast.workspace.intellij.read.hosted

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.VfsPassiveReadAdmissionFailure
import io.github.amichne.kast.workspace.contract.VfsPassiveReadUnavailableCause
import io.github.amichne.kast.workspace.intellij.read.IntellijReadCounter
import io.github.amichne.kast.workspace.intellij.read.IntellijReadObservation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The freshness of one read attempt. An interrupted check runs again, because it observed nothing. The first rejection
 * ends the attempt: evaluation can omit evidence after it, so each later check returns the same rejection and the reply
 * names that cause instead of an unexplained incomplete answer.
 */
internal class HostedReadFreshness(
    val beforeWrite: () -> Refinement<Unit, HostedQueryFailure>,
    observe: suspend () -> Refinement<Unit, HostedQueryFailure>,
    observation: IntellijReadObservation = IntellijReadObservation.None,
) {
    private sealed interface State {
        data object Current : State

        data class Ended(val rejection: Refinement.Rejected<HostedQueryFailure>) : State
    }

    private val state = MutableStateFlow<State>(State.Current)

    val current: suspend () -> Refinement<Unit, HostedQueryFailure> = {
        when (val known = state.value) {
            is State.Ended -> known.rejection
            State.Current ->
                when (val observed = awaitUnpreemptedFreshness(observation, observe)) {
                    is Refinement.Refined -> observed
                    is Refinement.Rejected -> end(observed)
                }
        }
    }

    private fun end(rejection: Refinement.Rejected<HostedQueryFailure>): Refinement.Rejected<HostedQueryFailure> {
        state.compareAndSet(State.Current, State.Ended(rejection))
        return when (val first = state.value) {
            is State.Ended -> first.rejection
            State.Current -> rejection
        }
    }
}

/** Repeats a check that a pending write interrupted. The caller's deadline or cancellation bounds the wait. */
internal suspend fun <Value> awaitUnpreemptedFreshness(
    observation: IntellijReadObservation,
    observe: suspend () -> Refinement<Value, HostedQueryFailure>,
): Refinement<Value, HostedQueryFailure> {
    while (true) {
        val observed = observe()
        if (observed !is Refinement.Rejected || observed.failure != PREEMPTED) return observed
        observation.count(IntellijReadCounter.EPOCH_READ_PREEMPTIONS)
        delay(READ_PREEMPTION_PAUSE_MILLIS)
    }
}

private val PREEMPTED =
    HostedQueryFailure.Freshness(
        VfsPassiveReadAdmissionFailure.Unavailable(VfsPassiveReadUnavailableCause.ReadPreempted)
    )

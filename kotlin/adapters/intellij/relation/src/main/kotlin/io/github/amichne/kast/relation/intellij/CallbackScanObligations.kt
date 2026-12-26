package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause

/** What one formal scan leaves to prove. An unread route stays open, also when each enclosing body has a proof. */
internal class CallbackScanObligations {
    private val recorded = linkedSetOf<CallbackInvocationFlowCause>()
    private var everyRouteRead = true

    val causes: Set<CallbackInvocationFlowCause>
        get() = recorded.toSet()

    operator fun plusAssign(cause: CallbackInvocationFlowCause) {
        recorded += cause
    }

    operator fun plusAssign(causes: Set<CallbackInvocationFlowCause>) {
        recorded += causes
    }

    /** A route of the parameter that the scan cannot follow. No proof of an enclosing body accounts for it. */
    fun unread(cause: CallbackInvocationFlowCause) {
        recorded += cause
        everyRouteRead = false
    }

    /** Only the proofs of enclosing bodies are left. */
    fun followsEachRoute(): Boolean =
        everyRouteRead && recorded.all { it == CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION }
}

package io.github.amichne.kast.protocol.wire.presentation

import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ChangeIntentDocument
import io.github.amichne.kast.protocol.contract.QueryExecutionModeDocument

/** Retained request meaning used to admit the Host's supported operation set. */
sealed interface HostedRequestEffect {
    data class Operation(val operation: CanonicalOperation) : HostedRequestEffect

    data class QueryRun(val executionMode: QueryExecutionModeDocument) : HostedRequestEffect

    data class ChangePlan(val intent: ChangeIntentDocument) : HostedRequestEffect

    data class ChangeApply(val planIdentity: io.github.amichne.kast.protocol.contract.ProtocolText) :
        HostedRequestEffect

    data class ChangeRecover(val planIdentity: io.github.amichne.kast.protocol.contract.ProtocolText) :
        HostedRequestEffect

    /** The Host finds the edit, so the request can have no plan identity. */
    data object ChangeRestore : HostedRequestEffect

    /** The Host inspects and edits in one request, so no plan exists before it. */
    data object ChangeCleanup : HostedRequestEffect
}

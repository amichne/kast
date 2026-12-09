package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.ValueFlowUnsupportedCause
import io.github.amichne.kast.relation.contract.ValueProducerSeedRejection

/** The seed rejection that keeps each reason the initial value of a producer seed could not be traced. */
internal fun ValueFlowUnsupportedCause.producerSeedRejection(): ValueProducerSeedRejection =
    when (this) {
        ValueFlowUnsupportedCause.WORK_LIMIT_REACHED -> ValueProducerSeedRejection.WORK_LIMIT_REACHED
        ValueFlowUnsupportedCause.TIME_LIMIT_REACHED -> ValueProducerSeedRejection.TIME_LIMIT_REACHED
        ValueFlowUnsupportedCause.BYTE_LIMIT_REACHED -> ValueProducerSeedRejection.BYTE_LIMIT_REACHED
        ValueFlowUnsupportedCause.RESULT_LIMIT_REACHED -> ValueProducerSeedRejection.GRANT_TOO_SMALL
        ValueFlowUnsupportedCause.FINALLY_UNSUPPORTED -> ValueProducerSeedRejection.FINALLY_UNSUPPORTED
        ValueFlowUnsupportedCause.ABRUPT_COMPLETION -> ValueProducerSeedRejection.ABRUPT_COMPLETION
        ValueFlowUnsupportedCause.EXTERNAL_CALL -> ValueProducerSeedRejection.EXTERNAL_CALL
        ValueFlowUnsupportedCause.UNMODELED_CALL -> ValueProducerSeedRejection.UNMODELED_CALL
        ValueFlowUnsupportedCause.MUTABLE_CONTROL_FLOW -> ValueProducerSeedRejection.MUTABLE_CONTROL_FLOW
        ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION -> ValueProducerSeedRejection.UNSUPPORTED_EXPRESSION
        ValueFlowUnsupportedCause.UNRESOLVED_REFERENCE -> ValueProducerSeedRejection.UNRESOLVED_REFERENCE
        ValueFlowUnsupportedCause.UNSUPPORTED_PROPERTY -> ValueProducerSeedRejection.UNSUPPORTED_PROPERTY
        ValueFlowUnsupportedCause.UNSUPPORTED_RETURN -> ValueProducerSeedRejection.UNSUPPORTED_RETURN
        ValueFlowUnsupportedCause.NESTED_EXECUTION -> ValueProducerSeedRejection.NESTED_EXECUTION
        ValueFlowUnsupportedCause.OUTSIDE_DOMAIN -> ValueProducerSeedRejection.OUTSIDE_DOMAIN
        ValueFlowUnsupportedCause.ACCESS_PATH_DEPTH_EXCEEDED -> ValueProducerSeedRejection.ACCESS_PATH_DEPTH_EXCEEDED
        ValueFlowUnsupportedCause.CALL_CONTEXT_DEPTH_EXCEEDED -> ValueProducerSeedRejection.CALL_CONTEXT_DEPTH_EXCEEDED
        ValueFlowUnsupportedCause.RECURSIVE_SOURCE_CALL -> ValueProducerSeedRejection.RECURSIVE_SOURCE_CALL
        ValueFlowUnsupportedCause.JAVA_BOUNDARY -> ValueProducerSeedRejection.JAVA_BOUNDARY
        ValueFlowUnsupportedCause.UNPROVEN_DISPATCH -> ValueProducerSeedRejection.UNPROVEN_DISPATCH
    }

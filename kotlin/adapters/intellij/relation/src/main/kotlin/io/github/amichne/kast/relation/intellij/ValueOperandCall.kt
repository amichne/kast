package io.github.amichne.kast.relation.intellij

import io.github.amichne.kast.relation.contract.ValueInvocation
import io.github.amichne.kast.relation.contract.ValueRole
import io.github.amichne.kast.relation.contract.ValueTransferKind

/** The call that a value enters as its receiver or as one of its arguments. */
internal sealed interface ValueOperandCall {
    data class Entered(val invocation: ValueInvocation, val transfer: ValueTransferKind) : ValueOperandCall

    data object Absent : ValueOperandCall
}

internal fun ValueRole.operandCall(): ValueOperandCall =
    when (this) {
        is ValueRole.Receiver -> ValueOperandCall.Entered(call, ValueTransferKind.RECEIVER)
        is ValueRole.Argument -> ValueOperandCall.Entered(call, ValueTransferKind.ARGUMENT)
        ValueRole.ExpressionResult,
        is ValueRole.LoopResult,
        is ValueRole.StringConversionResult,
        ValueRole.LocalBinding,
        ValueRole.LocalRead,
        is ValueRole.Formal,
        ValueRole.Return,
        ValueRole.PropertyAssignment -> ValueOperandCall.Absent
    }

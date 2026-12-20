package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalWriter

internal fun CanonicalWriter.transferEvidence(evidence: ValueTransferEvidence) {
    when (evidence) {
        ValueTransferEvidence.Direct -> field("DIRECT")
        is ValueCapturedAssignment -> capturedAssignment(evidence)
        is ValueStringContent -> {
            field("STRING_CONTENT")
            range(evidence.templateRange)
            range(evidence.entryRange)
            range(evidence.inputRange)
            field(evidence.input.name)
            field(evidence.nullAlternative.name)
        }
        is ValueJavaIntDivision -> javaIntDivision(evidence)
        is ValueIntArithmetic -> {
            field("PRIMITIVE_DERIVATION")
            field(evidence.rule.name)
            field(evidence.callable.compilerIdentity.value)
            field(evidence.authority.name)
            field(evidence.callable.moduleName.value)
            field(evidence.input.name)
            range(evidence.inputRange)
            range(evidence.resultRange)
        }
        is ValueSourceTransfer -> sourceOperation(evidence.operation)
        is ValueLoopTransfer -> {
            field("LOOP_TRANSFER")
            field(evidence.receiverKind.name)
            field("NORMAL_TRUE")
            loopProtocol(evidence.iteration.protocol)
            when (evidence) {
                is ValueLoopTransfer.Advance -> field("ADVANCE")
            }
        }
        is ValueTransferEvidence.NormalBranchResult -> {
            field("NORMAL_BRANCH_RESULT")
            range(evidence.tryRange)
            range(evidence.branchRange)
            when (val alternative = evidence.alternative) {
                ValueTryBranchAlternative.TryBody -> field("TRY_BODY")
                is ValueTryBranchAlternative.CatchBody -> {
                    field("CATCH_BODY")
                    field(alternative.index.value.toString())
                }
            }
            field("NORMAL_COMPLETION")
        }
    }
}

internal fun CanonicalWriter.site(site: ValueSite) {
    valueState(site)
    endpoint(site.enclosing)
    range(site.range)
    valueRole(site.role)
    localVersion(site.localVersion)
}

internal fun CanonicalWriter.localVersion(version: ValueLocalVersion) {
    when (version) {
        ValueLocalVersion.Unversioned -> Unit
        is ValueLocalVersion.Defined -> {
            field("LOCAL_VALUE_VERSION")
            range(version.declaration)
            range(version.block)
            range(version.definition)
            range(version.rhs)
            when (val origin = version.origin) {
                ValueLocalVersion.Origin.StraightLine -> Unit
                is ValueCapturedAssignment -> capturedAssignment(origin)
            }
            when (val end = version.end) {
                is ValueLocalVersion.End.CapturedWrite -> {
                    field("CAPTURED_WRITE")
                    capturedAssignment(end.write)
                }
                is ValueLocalVersion.End.BlockEnd -> {
                    field("BLOCK_END")
                    range(end.range)
                }
                is ValueLocalVersion.End.NextWrite -> {
                    field("NEXT_WRITE")
                    range(end.range)
                    range(end.rhs)
                }
            }
        }
    }
}

private fun CanonicalWriter.capturedAssignment(write: ValueCapturedAssignment) {
    field("CAPTURED_ASSIGNMENT")
    range(write.declaration)
    range(write.assignment)
    valueCall(write.producer)
    declaredCallbackBinding(write.binding)
}

internal fun CanonicalWriter.valueRole(role: ValueRole) {
    when (role) {
        is ValueRole.StringConversionResult -> {
            field("STRING_CONVERSION_RESULT")
            endpoint(role.invocation.enclosing)
            endpoint(role.invocation.callable)
            range(role.invocation.range)
        }
        ValueRole.ExpressionResult -> field("EXPRESSION_RESULT")
        is ValueRole.LoopResult -> {
            field("LOOP_RESULT")
            when (role.result) {
                is ValueLoopResult.Iterator -> field("ITERATOR")
                is ValueLoopResult.Element -> field("ELEMENT_NORMAL_TRUE")
            }
            loopProtocol(role.result.protocol)
        }
        ValueRole.LocalBinding -> field("LOCAL_BINDING")
        ValueRole.LocalRead -> field("LOCAL_READ")
        ValueRole.Return -> field("RETURN")
        ValueRole.PropertyAssignment -> field("PROPERTY_ASSIGNMENT")
        is ValueRole.Argument -> {
            field("ARGUMENT")
            endpoint(role.call.enclosing)
            endpoint(role.call.callable)
            range(role.call.range)
            field(role.position.value.toString())
        }
        is ValueRole.Receiver -> {
            field("RECEIVER")
            field(role.kind.name)
            endpoint(role.call.enclosing)
            endpoint(role.call.callable)
            range(role.call.range)
        }
        is ValueRole.Formal -> {
            field("FORMAL")
            formalPosition(role.position)
        }
    }
}

private fun CanonicalWriter.loopProtocol(protocol: ValueLoopProtocol) {
    protocol.invocations().forEach { invocation ->
        site(invocation.resultSite())
        endpoint(invocation.callable)
    }
}

private fun CanonicalWriter.javaIntDivision(evidence: ValueJavaIntDivision) {
    field("JAVA_INT_DIVISION_V1")
    range(evidence.inputRange)
    range(evidence.divisorRange)
    range(evidence.resultRange)
    field(evidence.divisor.toString())
}

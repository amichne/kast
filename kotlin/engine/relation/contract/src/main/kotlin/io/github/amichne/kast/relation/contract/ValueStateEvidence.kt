package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalWriter

internal fun ValueSite.stateEndpoints(includeFormal: Boolean = true): List<RelationEndpoint> = buildList {
    localVersion.addCapturedEndpointsTo(this)
    (role as? ValueRole.LoopResult)?.result?.protocol?.invocations()?.forEach {
        add(it.enclosing)
        add(it.callable)
    }
    valuePath.segments.forEach { addAll(it.reviewedPathEndpoints()) }
    callStack.frames.forEach { addAll(it.stateEndpoints()) }
    conditions.facts.forEach { condition ->
        if (condition is ValueCondition.StableLocal) condition.version.addCapturedEndpointsTo(this)
        val origin = condition.origin
        add(origin.execution.enclosing)
        origin.valuePath.segments.forEach { addAll(it.reviewedPathEndpoints()) }
        origin.callStack.frames.forEach { addAll(it.stateEndpoints()) }
    }
    val formal = (role as? ValueRole.Formal)?.position as? ValueFormalPosition.Parameter
    if (includeFormal && formal != null) add(formal.parameter.callable)
}

private fun ValueLocalVersion.addCapturedEndpointsTo(endpoints: MutableList<RelationEndpoint>) {
    if (this !is ValueLocalVersion.Defined) return
    if (origin is ValueCapturedAssignment) endpoints.add(origin.producer.callable)
    if (end is ValueLocalVersion.End.CapturedWrite) endpoints.add(end.write.producer.callable)
}

internal fun ValueCallFrame.stateEndpoints(): List<RelationEndpoint> = buildList {
    add(invocation.enclosing)
    if (invocation is ValueInvocation) add(invocation.callable)
    add(callee.enclosing)
    when (val proof = target) {
        ValueCallTarget.Direct -> Unit
        is ValueCallTarget.Implementation -> {
            add(proof.dispatch.batch.request.subject)
            proof.dispatch.batch.facts.forEach { fact ->
                add(fact.subject)
                add(fact.source)
                add(fact.target)
            }
        }
    }
}

internal fun CanonicalWriter.valueState(site: ValueSite) {
    valueState(site.executionOwner, site.valuePath, site.callStack)
    field(site.conditions.facts.size.toString())
    site.conditions.facts.forEach { condition ->
        when (condition) {
            is ValueCondition.ReviewedCallbackNormalReturn -> reviewedNormalReturn(condition)
            is ReviewedGroupMembership -> reviewedGroupMembership(condition)
            is ReviewedGroupKeyRepresentative -> reviewedGroupKeyRepresentative(condition)
            is ReviewedPredicateAccepts -> reviewedPredicateAccepts(condition)
            is ReviewedCallbackResultNonNull -> reviewedCallbackResultNonNull(condition)
            is ValueCondition.ReviewedCollectionNormalResult -> reviewedCollectionNormalResult(condition)
            is ValueCondition.ReviewedEntryKeyUnique -> reviewedEntryKeyUnique(condition)
            is ValueCondition.ReviewedMappedKeySurvives -> reviewedMappedKeySurvives(condition)
            is ValueCondition.ReviewedPreservedKeySurvives -> reviewedPreservedKeySurvives(condition)
            is ValueCondition.ReviewedEntryComponentStable -> reviewedEntryComponentStable(condition)
            is ValueCondition.ReviewedEntryPrefixNormal -> reviewedEntryPrefixNormal(condition)
            is ValueCondition.DeclaredCallbackResult -> declaredResultCondition(condition)
            is ValueCondition.StableLocal -> {
                field("STABLE_LOCAL")
                conditionOrigin(condition.origin)
                range(condition.useRange)
                localVersion(condition.version)
                field(condition.originalType.value)
                field(condition.refinedType.value)
            }
            is ValueCondition.ReceiverNonNull -> {
                field("RECEIVER_NON_NULL")
                conditionOrigin(condition.origin)
                range(condition.useRange)
            }
            is ValueCondition.StableReceiver -> stableReceiver(condition)
            is ValueCondition.StringContentNonNull -> {
                field("STRING_CONTENT_NON_NULL")
                conditionOrigin(condition.origin)
                range(condition.useRange)
                range(condition.entryRange)
            }
            is ValueCondition.CastSuccess -> {
                field("CAST_SUCCESS")
                conditionOrigin(condition.origin)
                range(condition.useRange)
                field(condition.kind.name)
                field(condition.originalType.value)
                field(condition.targetType.value)
            }
        }
    }
}

private fun CanonicalWriter.declaredResultCondition(condition: ValueCondition.DeclaredCallbackResult) {
    field("DECLARED_CALLBACK_RESULT")
    conditionOrigin(condition.origin)
    range(condition.useRange)
    declaredCallbackBinding(condition.binding)
}

internal fun CanonicalWriter.conditionOrigin(origin: ValueConditionOrigin) {
    endpoint(origin.execution.enclosing)
    range(origin.execution.range)
    field(origin.execution.identity.host.compiler.value)
    range(origin.range)
    valueRole(origin.role)
    valueState(origin.execution, origin.valuePath, origin.callStack)
}

private fun CanonicalWriter.valueState(
    execution: ValueExecutionOwner,
    path: ValueAccessPath,
    stack: ValueCallStack,
) {
    executionContext(execution.context)
    field(path.depth.toString())
    path.segments.forEach { segment ->
        when (segment) {
            ValuePathSegment.Element -> field("ELEMENT")
            is ValuePathSegment.PairComponent -> {
                field("PAIR_COMPONENT")
                reviewedTupleOrigin(segment.origin)
                field(segment.slot.name)
            }
            is ValuePathSegment.MapEntryComponent -> {
                field("MAP_ENTRY_COMPONENT")
                reviewedMapEntryOrigin(segment.entry)
                field(segment.slot.name)
            }
            is ValuePathSegment.Field -> {
                field("FIELD")
                endpoint(segment.field.declaration)
            }
        }
    }
    field(stack.frames.size.toString())
    stack.frames.forEach { frame -> callFrame(frame) }
}

internal fun CanonicalWriter.executionContext(context: ValueExecutionContext) {
    when (context) {
        ValueExecutionContext.Declaration -> Unit
        is ValueExecutionContext.DeclaredCallback -> {
            field("DECLARED_CALLBACK_VALUE")
            declaredCallbackBinding(context.binding)
        }
        is ValueExecutionContext.ReviewedCallback -> {
            field("REVIEWED_CALLBACK_VALUE")
            reviewedCallbackBinding(context.binding)
        }
        is ValueExecutionContext.Callback -> {
            field("CAPTURED_EXECUTION")
            field(context.body.compilerIdentity.value)
            range(context.body.range)
            field(context.invocations.size.toString())
            context.invocations.forEach { frame ->
                field(frame.body.compilerIdentity.value)
                callFrame(frame.supply.frame)
                range(frame.supply.parameter.range)
                field(frame.supply.position.value.toString())
                field(frame.invocation.canonicalProjection())
            }
            field("SELECTED_INVOCATION")
            callFrame(context.selectedInvocation.supply.frame)
            body(context.selectedInvocation.supply.invocationOwner)
            occurrence(context.selectedInvocation.supply.parameter)
            field(context.selectedInvocation.supply.position.value.toString())
            field(context.selectedInvocation.invocation.canonicalProjection())
        }
    }
}

internal fun CanonicalWriter.callFrame(frame: ValueCallFrame) {
    valueCall(frame.invocation)
    endpoint(frame.callee.enclosing)
    range(frame.callee.range)
    field(frame.callee.identity.host.compiler.value)
    when (val target = frame.target) {
        ValueCallTarget.Direct -> field("DIRECT")
        is ValueCallTarget.Implementation -> {
            field("IMPLEMENTATION")
            field(target.dispatch.identity.canonical)
            field(target.relation.canonicalProjection())
            sourceOwnership(target.ownership)
        }
    }
}

private fun CanonicalWriter.sourceOwnership(ownership: ValueSourceOwnership) {
    val root = ownership.root
    field(ownership.basis.workspaceRoot.value)
    field(ownership.basis.revisionKey)
    field(root.module.value)
    field(root.project.buildRoot.value)
    field(root.project.projectPath.value)
    field(root.sourceSet.value)
    field(root.sourceRoot.value)
    field(root.sourceKind.name)
    field(root.provenance.name)
}

internal fun CanonicalWriter.valueCall(call: ValueInvocation) {
    endpoint(call.enclosing)
    range(call.range)
    endpoint(call.callable)
    range(call.executionOwner.range)
    field(call.executionOwner.identity.host.compiler.value)
}

internal fun CanonicalWriter.formalPosition(position: ValueFormalPosition) {
    when (position) {
        is ValueFormalPosition.Parameter -> {
            field("PARAMETER")
            endpoint(position.parameter.callable)
            field(position.parameter.position.value.toString())
            field(position.parameter.name.value)
            range(position.parameter.range)
            val execution = position.parameter.executionOwner
            endpoint(execution.enclosing)
            range(execution.range)
            field(execution.identity.host.compiler.value)
        }
        is ValueFormalPosition.Receiver -> {
            field("RECEIVER")
            field(position.kind.name)
        }
    }
}

internal fun CanonicalWriter.sourceOperation(operation: ValueSourceOperation) {
    when (operation) {
        is ValueSourceOperation.DeclaredCallbackResult -> {
            field("DECLARED_CALLBACK_RESULT")
            declaredCallbackBinding(operation.binding)
        }
        is ValueSourceOperation.Enter -> {
            field("ENTER")
            callFrame(operation.frame)
            formalPosition(operation.position)
        }
        is ValueSourceOperation.Return -> {
            field("RETURN")
            callFrame(operation.frame)
        }
        is ValueSourceOperation.SeedReturn -> {
            field("SEED_RETURN")
            callFrame(operation.frame)
        }
        is ValueSourceOperation.CallbackReturn -> {
            field("CALLBACK_RETURN")
            captureInvocation(operation.invocation)
            callFrame(operation.frame)
        }
        is ValueSourceOperation.CallbackArgumentEntry -> {
            field("CALLBACK_ARGUMENT_ENTRY")
            captureInvocation(operation.invocation)
            callFrame(operation.supplierFrame)
            formalPosition(ValueFormalPosition.Parameter(operation.parameter))
            range(operation.argumentRange)
        }
        is ValueSourceOperation.ReadField -> {
            field("READ_FIELD")
            endpoint(operation.field.declaration)
        }
        is ValueSourceOperation.ConstructField -> {
            field("CONSTRUCT_FIELD")
            valueCall(operation.call)
            formalPosition(ValueFormalPosition.Parameter(operation.storage.parameter))
            endpoint(operation.storage.field.declaration)
        }
    }
}

private fun CanonicalWriter.captureInvocation(invocation: ValueCaptureInvocation) {
    field(invocation.body.compilerIdentity.value)
    range(invocation.body.range)
    callFrame(invocation.supply.frame)
    range(invocation.supply.parameter.range)
    field(invocation.supply.position.value.toString())
    field(invocation.invocation.canonicalProjection())
}

internal fun CanonicalWriter.declaredCallbackBinding(binding: DeclaredCallbackValueBinding) {
    endpoint(binding.enclosing)
    body(binding.body)
    occurrence(binding.contract.occurrence)
    body(binding.contract.owner)
    field(binding.contract.target.compilerIdentity.value)
    field(binding.contract.target.file.stableValue)
    range(binding.contract.target.range)
    field(binding.contract.position.value.toString())
    contractAuthority(binding.contract.authority)
    field(binding.contract.invocationKind.name)
    field(binding.resultEffect.name)
}

private fun CanonicalWriter.stableReceiver(condition: ValueCondition.StableReceiver) {
    field("STABLE_RECEIVER")
    conditionOrigin(condition.origin)
    range(condition.useRange)
    field(condition.kind.name)
    field(condition.originalType.value)
    field(condition.refinedType.value)
}

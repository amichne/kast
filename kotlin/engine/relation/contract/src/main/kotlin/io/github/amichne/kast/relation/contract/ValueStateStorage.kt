package io.github.amichne.kast.relation.contract

/** A conservative detached estimate counts every proof reference without an interning cache. */
internal fun valueStateStorageBytes(site: ValueSite): Long =
    valuePathStorageBytes(site.valuePath)
        .addBytes(site.callStack.frames.fold(0L) { sum, frame -> sum.addBytes(valueFrameStorageBytes(frame)) })
        .addBytes(valueExecutionStorageBytes(site.executionOwner))
        .addBytes(valueConditionsStorageBytes(site.conditions))

internal fun valueConditionsStorageBytes(conditions: ValueConditions): Long =
    conditions.facts.fold(0L) { sum, condition -> sum.addBytes(valueConditionStorageBytes(condition)) }

private fun valueConditionStorageBytes(condition: ValueCondition): Long {
    val origin = condition.origin
    return VALUE_CALL_PROOF_BYTES.addBytes(origin.execution.enclosing.detachedTextUnits().multiplyBytes(2))
        .addBytes(valueExecutionStorageBytes(origin.execution))
        .addBytes(valuePathStorageBytes(origin.valuePath))
        .addBytes(origin.callStack.frames.fold(0L) { sum, frame -> sum.addBytes(valueFrameStorageBytes(frame)) })
        .addBytes(
            when (condition) {
                is ValueCondition.StringContentNonNull -> STRING_CONTENT_CONDITION_BYTES
                is ValueCondition.DeclaredCallbackResult -> condition.binding.retainedBytes
                is ValueCondition.ReviewedCallbackNormalReturn -> condition.binding.retainedBytes
                is ReviewedGroupMembership -> condition.entry.retainedBytes
                is ReviewedGroupKeyRepresentative -> condition.entry.retainedBytes
                is ReviewedPredicateAccepts -> condition.binding.retainedBytes
                is ReviewedCallbackResultNonNull -> condition.binding.retainedBytes
                is ValueCondition.ReviewedCollectionNormalResult -> condition.binding.retainedBytes
                is ValueCondition.ReviewedEntryKeyUnique -> condition.entry.retainedBytes
                is ValueCondition.ReviewedMappedKeySurvives -> condition.entry.retainedBytes
                is ValueCondition.ReviewedPreservedKeySurvives -> condition.entry.retainedBytes
                is ValueCondition.ReviewedEntryPrefixNormal ->
                    condition.entry.retainedBytes.addBytes(condition.binding.retainedBytes)
                is ValueCondition.ReviewedEntryComponentStable ->
                    condition.entry.retainedBytes.addBytes(condition.binding.retainedBytes)
                is ValueCondition.StableLocal ->
                    VALUE_CALL_PROOF_BYTES.addBytes(
                            condition.version.execution.enclosing.detachedTextUnits().multiplyBytes(2)
                        )
                        .addBytes(condition.version.capturedStorageBytes())
                        .addBytes(condition.originalType.value.length.toLong().multiplyBytes(2))
                        .addBytes(condition.refinedType.value.length.toLong().multiplyBytes(2))
                is ValueCondition.ReceiverNonNull -> 0L
                is ValueCondition.StableReceiver ->
                    condition.originalType.value.length
                        .toLong()
                        .multiplyBytes(2)
                        .addBytes(condition.refinedType.value.length.toLong().multiplyBytes(2))
                is ValueCondition.CastSuccess ->
                    condition.originalType.value.length
                        .toLong()
                        .multiplyBytes(2)
                        .addBytes(condition.targetType.value.length.toLong().multiplyBytes(2))
            }
        )
}

internal fun ValueLocalVersion.Defined.capturedStorageBytes(): Long {
    val definition = if (origin is ValueCapturedAssignment) origin.storageBytes else 0L
    return if (end is ValueLocalVersion.End.CapturedWrite) definition.addBytes(end.write.storageBytes) else definition
}

internal fun valueExecutionStorageBytes(execution: ValueExecutionOwner): Long =
    when (val context = execution.context) {
        ValueExecutionContext.Declaration -> 0L
        is ValueExecutionContext.ReviewedCallback -> context.binding.retainedBytes
        is ValueExecutionContext.DeclaredCallback -> context.binding.retainedBytes
        is ValueExecutionContext.Callback ->
            (context.invocations + context.selectedInvocation).fold(VALUE_CALL_PROOF_BYTES) { total, frame ->
                total
                    .addBytes(frame.invocation.retainedBytes)
                    .addBytes(valueFrameStorageBytes(frame.supply.frame))
                    .addBytes(VALUE_CALL_PROOF_BYTES)
            }
    }

private fun valuePathStorageBytes(path: ValueAccessPath): Long =
    path.segments.fold(0L) { sum, segment ->
        when (segment) {
            ValuePathSegment.Element -> sum.addBytes(VALUE_FIELD_PROOF_BYTES)
            is ValuePathSegment.PairComponent ->
                sum.addBytes(segment.origin.retainedBytes).addBytes(VALUE_FIELD_PROOF_BYTES)
            is ValuePathSegment.MapEntryComponent ->
                sum.addBytes(segment.entry.retainedBytes).addBytes(VALUE_FIELD_PROOF_BYTES)
            is ValuePathSegment.Field ->
                sum.addBytes(VALUE_FIELD_PROOF_BYTES)
                    .addBytes(segment.field.declaration.detachedTextUnits().multiplyBytes(2))
        }
    }

internal fun valueFrameStorageBytes(frame: ValueCallFrame): Long =
    VALUE_CALL_PROOF_BYTES.addBytes(frame.invocation.enclosing.detachedTextUnits().multiplyBytes(2))
        .addBytes(frame.invocation.callable.detachedTextUnits().multiplyBytes(2))
        .addBytes(frame.callee.enclosing.detachedTextUnits().multiplyBytes(2))
        .addBytes(valueCallTargetStorageBytes(frame.target))

internal fun sourceEvidenceStorageBytes(operation: ValueSourceOperation): Long =
    when (operation) {
        is ValueSourceOperation.Enter -> valueFrameStorageBytes(operation.frame).addBytes(VALUE_CALL_PROOF_BYTES)
        is ValueSourceOperation.Return -> valueFrameStorageBytes(operation.frame)
        is ValueSourceOperation.SeedReturn -> valueFrameStorageBytes(operation.frame)
        is ValueSourceOperation.DeclaredCallbackResult -> operation.binding.retainedBytes
        is ValueSourceOperation.CallbackReturn ->
            valueFrameStorageBytes(operation.frame)
                .addBytes(operation.invocation.invocation.retainedBytes)
                .addBytes(valueFrameStorageBytes(operation.invocation.supply.frame))
        is ValueSourceOperation.CallbackArgumentEntry ->
            valueFrameStorageBytes(operation.supplierFrame)
                .addBytes(operation.invocation.invocation.retainedBytes)
                .addBytes(valueFrameStorageBytes(operation.invocation.supply.frame))
                .addBytes(valueExecutionStorageBytes(operation.parameter.executionOwner))
                .addBytes(operation.parameter.callable.detachedTextUnits().multiplyBytes(2))
                .addBytes(operation.parameter.name.value.length.toLong().multiplyBytes(2))
                .addBytes(VALUE_CALL_PROOF_BYTES)
        is ValueSourceOperation.ReadField ->
            VALUE_FIELD_PROOF_BYTES.addBytes(operation.field.declaration.detachedTextUnits().multiplyBytes(2))
        is ValueSourceOperation.ConstructField ->
            VALUE_CALL_PROOF_BYTES.addBytes(operation.call.callable.detachedTextUnits().multiplyBytes(2))
                .addBytes(operation.storage.field.declaration.detachedTextUnits().multiplyBytes(2))
    }

internal fun ValueRole.hasReferenceReads(): Boolean =
    this == ValueRole.LocalBinding || (this is ValueRole.Formal && position is ValueFormalPosition.Parameter)

private const val VALUE_FIELD_PROOF_BYTES = 2048L
private const val VALUE_CALL_PROOF_BYTES = 4096L

private const val STRING_CONTENT_CONDITION_BYTES = 256L

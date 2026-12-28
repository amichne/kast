package io.github.amichne.kast.relation.contract

/** The evidence of one observed callback: its named-call policy, its own binding and each lambda that encloses it. */
val RelationCallbackObservation.evidence: CallbackEvidence
    get() =
        when (policy) {
            CallbackNamedCallPolicy.AdmittedInline -> CallbackEvidence.InlineParameter + flow.evidence()
            CallbackNamedCallPolicy.AdmittedDirect,
            is CallbackNamedCallPolicy.Excluded,
            is CallbackNamedCallPolicy.Unavailable -> flow.evidence()
        }

/** The evidence of a callable value or a formal invocation, which can also rest on the lambdas that enclose it. */
val RelationCallableObservation.evidence: CallbackEvidence
    get() =
        when (val target = target) {
            is RelationCallableTarget.DirectInvocations -> CallbackEvidence.ScannedBody
            is RelationCallableTarget.CallbackSupplies ->
                target.supplies.values.map { it.summary.evidence() }.combined()
            is RelationCallableTarget.NamedReference -> target.reference.flow.evidence()
            is RelationCallableTarget.ParameterInvocation -> target.suppliers.evidence()
            is RelationCallableTarget.UnavailableSupply,
            is RelationCallableTarget.UnavailableReference,
            is RelationCallableTarget.SourceLess -> CallbackEvidence.Unused
        }

internal fun CallbackInvocationFlowRead.evidence(): CallbackEvidence =
    when (this) {
        is CallbackInvocationFlowRead.Observed -> flow.evidence
        is CallbackInvocationFlowRead.Immutable -> flow.evidence
        is CallbackInvocationFlowRead.Unavailable,
        is CallbackInvocationFlowRead.ContractRejected -> CallbackEvidence.Unused
    }

internal fun CallbackInvocationFlow.readEvidence(): CallbackEvidence =
    binding.evidence(scan, obligations) + ownerBindings.evidence()

internal fun ImmutableCallbackInvocationFlow.readEvidence(): CallbackEvidence =
    scan.evidence() + uses.map { it.evidence() }.combined() + ownerBindings.evidence()

private fun NamedCallbackReferenceFlow.evidence(): CallbackEvidence =
    when (this) {
        is NamedCallbackReferenceFlow.Immutable -> flow.evidence
        is NamedCallbackReferenceFlow.Supplied -> summary.evidence()
        is NamedCallbackReferenceFlow.ReviewedSupply -> binding.evidence()
        is NamedCallbackReferenceFlow.Direct -> CallbackEvidence.ScannedBody
        is NamedCallbackReferenceFlow.Unavailable -> CallbackEvidence.Unused
    }

private fun CallbackSupplierInventoryEvidence.evidence(): CallbackEvidence =
    when (this) {
        is CallbackSupplierInventoryEvidence.Exhaustive ->
            CallbackEvidence.ScannedBody + inventory.partitions.map { it.ownerBindings.evidence() }.combined()
        is CallbackSupplierInventoryEvidence.Unavailable -> CallbackEvidence.Unused
    }

private fun ImmutableCallbackInvocationUse.evidence(): CallbackEvidence =
    when (this) {
        is ImmutableCallbackInvocationUse.Supplied -> summary.evidence()
        is ImmutableCallbackInvocationUse.Direct -> CallbackEvidence.ScannedBody
        is ImmutableCallbackInvocationUse.Unused -> CallbackEvidence.Unused
    }

private fun CallbackParameterSummary.evidence(): CallbackEvidence = scan.evidence() + ownerBindings.evidence()

private fun List<CallbackBodyBinding>.evidence(): CallbackEvidence = map { it.evidence() }.combined()

/** The execution of an owner keeps the lambdas that enclose the owner, so the read reaches each depth. */
private fun CallbackBodyBinding.evidence(): CallbackEvidence =
    when (val execution = execution) {
        CallbackOwnerExecution.Unproven -> binding.evidence(CallbackInvocationScan.INCOMPLETE, obligations)
        is CallbackOwnerExecution.Observed ->
            binding.evidence(execution.flow.scan, obligations) + execution.flow.evidence
        is CallbackOwnerExecution.Immutable -> execution.flow.evidence
    }

/** A scan that did not finish proves nothing about the runs of a body. */
private fun CallbackInvocationScan.evidence(): CallbackEvidence =
    when (this) {
        CallbackInvocationScan.EXHAUSTIVE -> CallbackEvidence.ScannedBody
        CallbackInvocationScan.INCOMPLETE,
        CallbackInvocationScan.NOT_APPLICABLE -> CallbackEvidence.Unused
    }

private fun CallbackBindingEvidence.evidence(
    scan: CallbackInvocationScan,
    obligations: Set<CallbackInvocationFlowCause>,
): CallbackEvidence =
    when (this) {
        is CallbackBindingEvidence.Bound,
        is CallbackBindingEvidence.Default -> scan.evidence()
        is CallbackBindingEvidence.Direct -> CallbackEvidence.ScannedBody
        // A refuted rule stays in the evidence that refuted it. It did not supply the answer.
        is CallbackBindingEvidence.DependencyContract ->
            if (CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED in obligations) CallbackEvidence.Unused
            else binding.evidence()
        is CallbackBindingEvidence.DeclaredInvoker ->
            if (CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED in obligations) CallbackEvidence.Unused
            else CallbackEvidence.declared(AppliedCallbackEffectRule(binding.rule, binding.target))
        // The digests of the `lazy` classes match the ones that Kast reviewed.
        is CallbackBindingEvidence.DeferredDependency -> CallbackEvidence.ReviewedStandardLibrary
        is CallbackBindingEvidence.Unavailable -> CallbackEvidence.Unused
    }

private fun CallbackDependencyContract.evidence(): CallbackEvidence =
    when (val authority = authority) {
        is CallbackDependencyContractAuthority.Binary -> authority.provenance.evidence()
        is CallbackDependencyContractAuthority.DeclaredByEffectSet ->
            CallbackEvidence.declared(AppliedCallbackEffectRule(authority.rule, target))
    }

private fun CallbackDependencyContractProvenance.evidence(): CallbackEvidence =
    when (this) {
        CallbackDependencyContractProvenance.KOTLIN_INLINE_BINARY_CONTRACT,
        CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER,
        // `forEach` is inline in each library version. The review adds only how often the lambda runs.
        CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_INT_ARRAY_FOR_EACH,
        CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH ->
            CallbackEvidence.InlineParameter
        CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT -> CallbackEvidence.AssertedContract
    }

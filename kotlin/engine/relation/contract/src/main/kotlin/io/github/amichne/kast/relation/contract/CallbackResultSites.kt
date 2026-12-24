package io.github.amichne.kast.relation.contract

/** Candidate sites come only from retained compiler identities and invocation proofs. */
object CallbackResultSites {
    fun callback(
        meaning: RelationMeaning,
        occurrence: RelationOccurrence,
        target: io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence,
        flow: CallbackInvocationFlowRead,
    ): List<CallbackResultSite> =
        when (meaning) {
            RelationMeaning.Callers -> callerSites(CallbackResultSite.Occurrence(occurrence), flow)
            RelationMeaning.Callees -> listOf(CallbackResultSite.Target(target))
            RelationMeaning.References,
            RelationMeaning.TypeUses,
            RelationMeaning.Implementations,
            RelationMeaning.Inheritors,
            RelationMeaning.Overrides,
            RelationMeaning.Supers -> emptyList()
        }

    /**
     * A declared invoker is the only destination of its edge. The registration stays on the observation as proof. Other
     * callbacks can qualify through a formal invocation even when the lexical caller is outside the scope.
     */
    private fun callerSites(
        lexical: CallbackResultSite.Occurrence,
        flow: CallbackInvocationFlowRead,
    ): List<CallbackResultSite> =
        when (flow) {
            is CallbackInvocationFlowRead.Observed ->
                when (val binding = flow.flow.binding) {
                    is CallbackBindingEvidence.DeclaredInvoker -> listOf(invoker(binding.binding))
                    is CallbackBindingEvidence.Direct ->
                        enclosed(flow.flow, listOf(lexical, CallbackResultSite.DirectInvocation(binding.binding)))
                    is CallbackBindingEvidence.Bound,
                    is CallbackBindingEvidence.Default,
                    is CallbackBindingEvidence.DeferredDependency,
                    is CallbackBindingEvidence.DependencyContract,
                    is CallbackBindingEvidence.Unavailable ->
                        enclosed(flow.flow, listOf(lexical) + flow.flow.invocations.map(CallbackResultSite::Invocation))
                }
            is CallbackInvocationFlowRead.Immutable -> listOf(lexical) + invocations(flow.flow)
            is CallbackInvocationFlowRead.Unavailable,
            is CallbackInvocationFlowRead.ContractRejected -> listOf(lexical)
        }

    /** An enclosing lambda with a declared invoker gives that invoker as the only destination of [flow] too. */
    private fun enclosed(flow: CallbackInvocationFlow, sites: List<CallbackResultSite>): List<CallbackResultSite> =
        when (val runner = flow.runs.runner) {
            is CallbackRunner.Invoker -> listOf(invoker(runner.binding))
            CallbackRunner.Direct,
            is CallbackRunner.InPlace,
            is CallbackRunner.Delegate,
            CallbackRunner.Nobody,
            is CallbackRunner.Unproven -> sites
        }

    private fun invoker(binding: CallbackDeclaredInvoker): CallbackResultSite =
        CallbackResultSite.Occurrence(RelationOccurrence.fromSource(binding.invoker.file, binding.invoker.range))

    fun reference(meaning: RelationMeaning, reference: NamedCallbackReference): List<CallbackResultSite> =
        when (meaning) {
            RelationMeaning.Callers ->
                listOf(CallbackResultSite.Occurrence(reference.occurrence)) +
                    when (val flow = reference.flow) {
                        is NamedCallbackReferenceFlow.Supplied ->
                            flow.summary.invocations.map(CallbackResultSite::Invocation)
                        is NamedCallbackReferenceFlow.Direct ->
                            listOf(CallbackResultSite.DirectInvocation(flow.binding))
                        is NamedCallbackReferenceFlow.Immutable -> invocations(flow.flow)
                        is NamedCallbackReferenceFlow.ReviewedSupply,
                        is NamedCallbackReferenceFlow.Unavailable -> emptyList()
                    }
            RelationMeaning.Callees -> listOf(CallbackResultSite.Target(reference.target.evidence))
            RelationMeaning.References,
            RelationMeaning.TypeUses,
            RelationMeaning.Implementations,
            RelationMeaning.Inheritors,
            RelationMeaning.Overrides,
            RelationMeaning.Supers -> emptyList()
        }

    fun suppliers(inventory: CompleteCallbackSupplierInventory): List<CallbackResultSite> =
        inventory.partitions.flatMap { partition -> partition.suppliers.flatMap { targets(it.value) } }.distinct()

    private fun targets(value: ImmutableCallbackValue): List<CallbackResultSite> =
        when (val origin = value.origin) {
            is ImmutableCallbackValueOrigin.Named -> listOf(CallbackResultSite.Target(origin.target.evidence))
            is ImmutableCallbackValueOrigin.Anonymous -> listOf(CallbackResultSite.AnonymousTarget(origin.body))
            is ImmutableCallbackValueOrigin.Returned -> targets(origin.factory.returnedValue)
        }

    private fun invocations(flow: ImmutableCallbackInvocationFlow): List<CallbackResultSite> =
        flow.uses.flatMap { use ->
            when (use) {
                is ImmutableCallbackInvocationUse.Direct -> listOf(CallbackResultSite.DirectInvocation(use.binding))
                is ImmutableCallbackInvocationUse.Supplied ->
                    use.summary.invocations.map(CallbackResultSite::Invocation)
                is ImmutableCallbackInvocationUse.Unused -> emptyList()
            }
        }
}

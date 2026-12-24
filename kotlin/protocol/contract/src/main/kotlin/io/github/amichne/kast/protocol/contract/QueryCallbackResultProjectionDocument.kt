package io.github.amichne.kast.protocol.contract

sealed interface QueryCallbackResultSiteDocument {
    data class Occurrence(val occurrence: RelationOccurrenceDocument) : QueryCallbackResultSiteDocument

    data class Invocation(val invocation: QueryCallbackInvocationDocument) : QueryCallbackResultSiteDocument

    data class DirectInvocation(val binding: QueryCallbackBindingDocument.Direct) : QueryCallbackResultSiteDocument

    data class Target(val target: QueryCallbackCallableDocument) : QueryCallbackResultSiteDocument

    data class AnonymousTarget(val body: QueryCallbackBodyDocument.Anonymous) : QueryCallbackResultSiteDocument
}

/** The proof universe and the exact site admitted into the selected result domain remain separate. */
sealed interface QueryCallbackResultProjectionDocument {
    fun admitsBasis(basis: ImpactSemanticBasisDocument): Boolean =
        when (this) {
            is Admitted -> this.basis == basis
            is Unproven -> true
        }

    fun admitsSubject(subject: QueryReferenceDocument.ExactSymbol): Boolean =
        when (this) {
            is Admitted -> this.subject == subject
            is Unproven -> true
        }

    fun admitsRelation(relation: RelationKindDocument): Boolean =
        when (this) {
            is Admitted -> this.relation == relation
            is Unproven -> true
        }

    data class Admitted(
        val subject: QueryReferenceDocument.ExactSymbol,
        val basis: ImpactSemanticBasisDocument,
        val domain: QueryRelationDomainFingerprint,
        val relation: RelationKindDocument,
        val site: QueryCallbackResultSiteDocument,
    ) : QueryCallbackResultProjectionDocument

    data class Unproven(val cause: QueryCallbackFlowCauseDocument) : QueryCallbackResultProjectionDocument

    fun admitsCallback(
        relation: RelationKindDocument,
        domain: QueryRelationDomainFingerprint,
        occurrence: RelationOccurrenceDocument,
        target: QueryCallbackTargetDocument,
        flow: QueryCallbackFlowDocument,
    ): Boolean =
        when (this) {
            is Unproven -> true
            is Admitted ->
                this.relation == relation &&
                    this.domain == domain &&
                    flow.admitsBasis(basis) &&
                    site.admitsCallback(relation, occurrence, target, flow)
        }

    fun admitsReference(
        domain: QueryRelationDomainFingerprint,
        occurrence: RelationOccurrenceDocument,
        reference: QueryNamedCallbackReferenceDocument,
    ): Boolean =
        when (this) {
            is Unproven -> true
            is Admitted ->
                this.domain == domain &&
                    reference.flow.admitsBasis(basis) &&
                    site in referenceResultSites(relation, occurrence, reference)
        }

    fun admitsSuppliers(
        domain: QueryRelationDomainFingerprint,
        suppliers: QueryCallbackSupplierInventoryDocument,
    ): Boolean =
        when (this) {
            is Unproven -> true
            is Admitted ->
                relation == RelationKindDocument.CALLEES &&
                    suppliers is QueryCallbackSupplierInventoryDocument.Exhaustive &&
                    this.domain == domain &&
                    basis == suppliers.basis &&
                    site in
                        suppliers.partitions.values.flatMap { partition ->
                            partition.suppliers.values.flatMap { resultTargets(it.value) }
                        }
        }
}

private fun QueryCallbackResultSiteDocument.admitsCallback(
    relation: RelationKindDocument,
    occurrence: RelationOccurrenceDocument,
    target: QueryCallbackTargetDocument,
    flow: QueryCallbackFlowDocument,
): Boolean =
    when (relation) {
        RelationKindDocument.CALLERS -> admitsCaller(occurrence, flow)
        // A compiled callee has no source site, so no result domain can admit it.
        RelationKindDocument.CALLEES ->
            when (target) {
                is QueryCallbackTargetDocument.Source -> this == QueryCallbackResultSiteDocument.Target(target.callable)
                is QueryCallbackTargetDocument.Binary -> false
            }
        RelationKindDocument.REFERENCES,
        RelationKindDocument.TYPE_USES,
        RelationKindDocument.IMPLEMENTATIONS,
        RelationKindDocument.INHERITORS,
        RelationKindDocument.OVERRIDES,
        RelationKindDocument.SUPERS -> false
    }

private fun QueryCallbackResultSiteDocument.admitsCaller(
    lexical: RelationOccurrenceDocument,
    flow: QueryCallbackFlowDocument,
): Boolean {
    val atCall = this == QueryCallbackResultSiteDocument.Occurrence(lexical)
    return when (flow) {
        is QueryCallbackFlowDocument.Observed ->
            when (val binding = flow.binding) {
                // The admitted occurrence must identify the declaration the rule names, even across source files.
                is QueryCallbackBindingDocument.DeclaredInvoker -> namesInvoker(binding)
                is QueryCallbackBindingDocument.Direct ->
                    atCall ||
                        this == QueryCallbackResultSiteDocument.DirectInvocation(binding) ||
                        namesEnclosingInvoker(flow, binding.owner)
                is QueryCallbackBindingDocument.DependencyContract ->
                    atCall || namesEnclosingInvoker(flow, binding.owner)
                is QueryCallbackBindingDocument.Bound ->
                    atCall ||
                        this is QueryCallbackResultSiteDocument.Invocation && invocation in flow.invocations.values ||
                        namesEnclosingInvoker(flow, binding.invocationOwner)
                is QueryCallbackBindingDocument.Default,
                is QueryCallbackBindingDocument.DeferredDependency,
                is QueryCallbackBindingDocument.Unavailable ->
                    atCall ||
                        this is QueryCallbackResultSiteDocument.Invocation && invocation in flow.invocations.values
            }
        is QueryCallbackFlowDocument.Immutable -> atCall || this in resultInvocations(flow.flow)
        is QueryCallbackFlowDocument.Unavailable,
        is QueryCallbackFlowDocument.ContractRejected -> atCall
    }
}

private fun QueryCallbackResultSiteDocument.namesInvoker(
    binding: QueryCallbackBindingDocument.DeclaredInvoker
): Boolean =
    this is QueryCallbackResultSiteDocument.Occurrence &&
        QueryCallbackCallableDocument(occurrence, binding.invoker).validCallable()

/** The member that runs an enclosing lambda also runs the callback that [owner] supplies or invokes in place. */
private fun QueryCallbackResultSiteDocument.namesEnclosingInvoker(
    flow: QueryCallbackFlowDocument.Observed,
    owner: QueryCallbackBodyDocument,
): Boolean =
    when (owner) {
        is QueryCallbackBodyDocument.Named -> false
        is QueryCallbackBodyDocument.Anonymous ->
            flow.ownerBindings.values
                .filter { it.body == owner }
                .any { binding ->
                    when (val execution = binding.execution) {
                        is QueryCallbackOwnerExecutionDocument.Observed -> namesInvokerOf(execution.flow)
                        is QueryCallbackOwnerExecutionDocument.Immutable,
                        QueryCallbackOwnerExecutionDocument.Unproven -> false
                    }
                }
    }

private fun QueryCallbackResultSiteDocument.namesInvokerOf(flow: QueryCallbackFlowDocument.Observed): Boolean =
    when (val binding = flow.binding) {
        is QueryCallbackBindingDocument.DeclaredInvoker -> namesInvoker(binding)
        is QueryCallbackBindingDocument.Bound -> namesEnclosingInvoker(flow, binding.invocationOwner)
        is QueryCallbackBindingDocument.Direct -> namesEnclosingInvoker(flow, binding.owner)
        is QueryCallbackBindingDocument.DependencyContract -> namesEnclosingInvoker(flow, binding.owner)
        is QueryCallbackBindingDocument.Default,
        is QueryCallbackBindingDocument.DeferredDependency,
        is QueryCallbackBindingDocument.Unavailable -> false
    }

private fun referenceResultSites(
    relation: RelationKindDocument,
    occurrence: RelationOccurrenceDocument,
    reference: QueryNamedCallbackReferenceDocument,
): List<QueryCallbackResultSiteDocument> =
    when (relation) {
        RelationKindDocument.CALLERS ->
            listOf(QueryCallbackResultSiteDocument.Occurrence(occurrence)) +
                when (val flow = reference.flow) {
                    is QueryNamedCallbackReferenceFlowDocument.Supplied ->
                        flow.invocations.values.map(QueryCallbackResultSiteDocument::Invocation)
                    is QueryNamedCallbackReferenceFlowDocument.Direct ->
                        listOf(QueryCallbackResultSiteDocument.DirectInvocation(flow.binding))
                    is QueryNamedCallbackReferenceFlowDocument.Immutable -> resultInvocations(flow.flow)
                    is QueryNamedCallbackReferenceFlowDocument.ReviewedSupply,
                    is QueryNamedCallbackReferenceFlowDocument.Unavailable -> emptyList()
                }
        RelationKindDocument.CALLEES -> listOf(QueryCallbackResultSiteDocument.Target(reference.target))
        RelationKindDocument.REFERENCES,
        RelationKindDocument.TYPE_USES,
        RelationKindDocument.IMPLEMENTATIONS,
        RelationKindDocument.INHERITORS,
        RelationKindDocument.OVERRIDES,
        RelationKindDocument.SUPERS -> emptyList()
    }

private fun resultTargets(value: QueryImmutableCallbackValueDocument): List<QueryCallbackResultSiteDocument> =
    when (val origin = value.origin) {
        is QueryImmutableCallbackValueOriginDocument.Named ->
            listOf(QueryCallbackResultSiteDocument.Target(origin.target))
        is QueryImmutableCallbackValueOriginDocument.Anonymous ->
            listOf(QueryCallbackResultSiteDocument.AnonymousTarget(origin.body))
        is QueryImmutableCallbackValueOriginDocument.Returned -> resultTargets(origin.factory.returnedValue)
    }

private fun resultInvocations(flow: QueryImmutableCallbackFlowDocument): List<QueryCallbackResultSiteDocument> =
    flow.uses.values.flatMap { use ->
        when (use) {
            is QueryImmutableCallbackUseDocument.Direct ->
                listOf(QueryCallbackResultSiteDocument.DirectInvocation(use.binding))
            is QueryImmutableCallbackUseDocument.Supplied ->
                use.invocations.values.map(QueryCallbackResultSiteDocument::Invocation)
            is QueryImmutableCallbackUseDocument.Unused -> emptyList()
        }
    }

internal fun QueryCallbackFlowDocument.admitsBasis(basis: ImpactSemanticBasisDocument): Boolean =
    when (this) {
        is QueryCallbackFlowDocument.Observed -> this.basis == basis
        is QueryCallbackFlowDocument.Immutable -> flow.sourceValue.source.enclosing.basis == basis
        is QueryCallbackFlowDocument.Unavailable,
        is QueryCallbackFlowDocument.ContractRejected -> true
    }

internal fun QueryNamedCallbackReferenceFlowDocument.admitsBasis(basis: ImpactSemanticBasisDocument): Boolean =
    when (this) {
        is QueryNamedCallbackReferenceFlowDocument.Supplied -> binding.invocation.callable.basis == basis
        is QueryNamedCallbackReferenceFlowDocument.ReviewedSupply -> binding.basis == basis
        is QueryNamedCallbackReferenceFlowDocument.Direct -> binding.basis == basis
        is QueryNamedCallbackReferenceFlowDocument.Immutable -> flow.sourceValue.source.enclosing.basis == basis
        is QueryNamedCallbackReferenceFlowDocument.Unavailable -> true
    }

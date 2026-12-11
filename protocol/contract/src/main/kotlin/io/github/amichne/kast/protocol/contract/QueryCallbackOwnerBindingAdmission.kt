package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.DetachedVirtualFileUrl

internal fun QueryCallbackFlowDocument.Observed.admitOwnerBindings(
    depth: Int
): Refinement<Unit, QueryCallbackDocumentFailure> {
    if (depth == 0) {
        when (val inventory = admitExecutionInventory()) {
            is Refinement.Rejected -> return inventory
            is Refinement.Refined -> Unit
        }
    }
    val owners =
        listOf(body) +
            invocations.values.map { it.owner } +
            listOfNotNull(
                (binding as? QueryCallbackBindingDocument.Bound)?.invocationOwner,
                (binding as? QueryCallbackBindingDocument.Direct)?.owner,
                (binding as? QueryCallbackBindingDocument.DependencyContract)?.owner,
                (binding as? QueryCallbackBindingDocument.DeclaredInvoker)
                    ?.owner
                    ?.let(QueryCallbackBodyDocument::Named),
            ) +
            invocations.values.flatMap { it.forwardings.values.map { hop -> hop.target.invocationOwner } } +
            when (val forwarding = forwarding) {
                QueryCallbackForwardingEvidenceDocument.InvocationRoutes -> emptyList()
                is QueryCallbackForwardingEvidenceDocument.ExhaustedGraph ->
                    forwarding.forwardings.values.map { it.target.invocationOwner }
            }
    return ownerBindings.values.admitOwnerBindings(owners, obligations.values, basis, depth)
}

internal fun List<QueryCallbackBodyBindingDocument>.admitOwnerBindings(
    owners: List<QueryCallbackBodyDocument>,
    obligations: List<QueryCallbackFlowCauseDocument>,
    basis: ImpactSemanticBasisDocument,
    depth: Int,
): Refinement<Unit, QueryCallbackDocumentFailure> {
    if (map { it.body }.distinct().size != size)
        return Refinement.Rejected(QueryCallbackDocumentFailure.DUPLICATE_OWNER_BINDING)
    for (owner in this) {
        if (owner.body !in owners) return Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)
        if (!obligations.containsAll(owner.obligations.values))
            return Refinement.Rejected(QueryCallbackDocumentFailure.MISSING_OBLIGATION)
        when (val admitted = owner.admitOwnerBinding(basis, depth)) {
            is Refinement.Rejected -> return admitted
            is Refinement.Refined -> Unit
        }
    }
    return Refinement.Refined(Unit)
}

private fun QueryCallbackBodyBindingDocument.admitOwnerBinding(
    basis: ImpactSemanticBasisDocument,
    depth: Int,
): Refinement<Unit, QueryCallbackDocumentFailure> {
    if (!body.validBody()) return Refinement.Rejected(QueryCallbackDocumentFailure.ANONYMOUS_IDENTITY_MISMATCH)
    if (
        obligations.values.distinct().size != obligations.values.size ||
            execution == QueryCallbackOwnerExecutionDocument.Unproven &&
                QueryCallbackFlowCauseDocument.NESTED_CALLBACK_EXECUTION !in obligations.values
    )
        return Refinement.Rejected(QueryCallbackDocumentFailure.MISSING_OBLIGATION)
    if (
        binding is QueryCallbackBindingDocument.Unavailable &&
            binding.cause !in obligations.values &&
            !execution.dischargesSupplyCause(binding.cause)
    )
        return Refinement.Rejected(QueryCallbackDocumentFailure.MISSING_OBLIGATION)
    when (val supplied = admitSupply(basis)) {
        is Refinement.Rejected -> return supplied
        is Refinement.Refined -> Unit
    }
    return admitExecution(basis, depth)
}

private fun QueryCallbackBodyBindingDocument.admitSupply(
    basis: ImpactSemanticBasisDocument
): Refinement<Unit, QueryCallbackDocumentFailure> =
    when (val supplied = supply) {
        QueryCallbackBodySupplyDocument.Stored -> admitUnavailableSupply(QueryCallbackFlowCauseDocument.STORED_CALLBACK)
        QueryCallbackBodySupplyDocument.Unsupported ->
            admitUnavailableSupply(QueryCallbackFlowCauseDocument.UNSUPPORTED_CALLBACK_SUPPLY)
        is QueryCallbackBodySupplyDocument.Returned -> admitReturnedSupply(supplied.occurrence)
        is QueryCallbackBodySupplyDocument.Invocation -> admitInvocationSupply(supplied, basis)
        is QueryCallbackBodySupplyDocument.DefaultParameter -> admitDefaultSupply(supplied.parameter)
        is QueryCallbackBodySupplyDocument.DirectInvocation -> admitDirectSupply(supplied.occurrence, basis)
    }

private fun QueryCallbackBodyBindingDocument.admitReturnedSupply(
    occurrence: RelationOccurrenceDocument
): Refinement<Unit, QueryCallbackDocumentFailure> =
    if (occurrence.contains(body.occurrence)) admitUnavailableSupply(QueryCallbackFlowCauseDocument.RETURNED_CALLBACK)
    else Refinement.Rejected(QueryCallbackDocumentFailure.CALLBACK_CONTAINMENT_MISMATCH)

private fun QueryCallbackBodyBindingDocument.admitDefaultSupply(
    parameter: RelationOccurrenceDocument
): Refinement<Unit, QueryCallbackDocumentFailure> {
    if (!parameter.contains(body.occurrence))
        return Refinement.Rejected(QueryCallbackDocumentFailure.CALLBACK_CONTAINMENT_MISMATCH)
    return when (val mapped = binding) {
        is QueryCallbackBindingDocument.Default -> mapped.admitDefaultMapping(parameter, body.occurrence)
        is QueryCallbackBindingDocument.Unavailable -> Refinement.Refined(Unit)
        is QueryCallbackBindingDocument.DeferredDependency,
        is QueryCallbackBindingDocument.DependencyContract,
        is QueryCallbackBindingDocument.DeclaredInvoker,
        is QueryCallbackBindingDocument.Bound,
        is QueryCallbackBindingDocument.Direct ->
            Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)
    }
}

private fun QueryCallbackBindingDocument.Default.admitDefaultMapping(
    suppliedParameter: RelationOccurrenceDocument,
    body: RelationOccurrenceDocument,
): Refinement<Unit, QueryCallbackDocumentFailure> {
    if (!parameter.validParameter() || !suppliedParameter.sameSite(parameter.parameter))
        return Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)
    if (!parameter.parameter.contains(defaultValue) || !defaultValue.contains(body))
        return Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)
    return Refinement.Refined(Unit)
}

private fun QueryCallbackBodyBindingDocument.admitDirectSupply(
    occurrence: RelationOccurrenceDocument,
    basis: ImpactSemanticBasisDocument,
): Refinement<Unit, QueryCallbackDocumentFailure> {
    if (!occurrence.contains(body.occurrence))
        return Refinement.Rejected(QueryCallbackDocumentFailure.CALLBACK_CONTAINMENT_MISMATCH)
    return when (val mapped = binding) {
        is QueryCallbackBindingDocument.Direct -> mapped.admitDirectMapping(occurrence, body.occurrence, basis)
        is QueryCallbackBindingDocument.Unavailable -> Refinement.Refined(Unit)
        is QueryCallbackBindingDocument.DeferredDependency,
        is QueryCallbackBindingDocument.DependencyContract,
        is QueryCallbackBindingDocument.DeclaredInvoker,
        is QueryCallbackBindingDocument.Bound,
        is QueryCallbackBindingDocument.Default ->
            Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)
    }
}

private fun QueryCallbackBindingDocument.Direct.admitDirectMapping(
    suppliedOccurrence: RelationOccurrenceDocument,
    body: RelationOccurrenceDocument,
    suppliedBasis: ImpactSemanticBasisDocument,
): Refinement<Unit, QueryCallbackDocumentFailure> {
    val owner =
        when (val admitted = this.owner.admitOwner()) {
            is Refinement.Rejected -> return admitted
            is Refinement.Refined -> admitted.value
        }
    if (basis != suppliedBasis || !suppliedOccurrence.sameSite(occurrence))
        return Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)
    if (!occurrence.contains(body) || !owner.contains(occurrence))
        return Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)
    return Refinement.Refined(Unit)
}

private fun QueryCallbackBodyBindingDocument.admitUnavailableSupply(
    cause: QueryCallbackFlowCauseDocument
): Refinement<Unit, QueryCallbackDocumentFailure> =
    if (binding == QueryCallbackBindingDocument.Unavailable(cause)) Refinement.Refined(Unit)
    else Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)

private fun QueryCallbackBodyBindingDocument.admitInvocationSupply(
    supply: QueryCallbackBodySupplyDocument.Invocation,
    basis: ImpactSemanticBasisDocument,
): Refinement<Unit, QueryCallbackDocumentFailure> {
    if (!supply.occurrence.contains(body.occurrence))
        return Refinement.Rejected(QueryCallbackDocumentFailure.CALLBACK_CONTAINMENT_MISMATCH)
    return when (val mapped = binding) {
        is QueryCallbackBindingDocument.Unavailable -> Refinement.Refined(Unit)
        is QueryCallbackBindingDocument.Default,
        is QueryCallbackBindingDocument.Direct ->
            Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)
        is QueryCallbackBindingDocument.DeferredDependency -> mapped.admitDeferredInvocation(supply, basis)
        is QueryCallbackBindingDocument.DependencyContract -> {
            val owner =
                when (val result = mapped.owner.admitOwner()) {
                    is Refinement.Refined -> result.value
                    is Refinement.Rejected -> return result
                }
            if (
                mapped.basis != basis ||
                    !supply.occurrence.sameSite(mapped.occurrence) ||
                    !owner.contains(mapped.occurrence)
            )
                Refinement.Rejected(QueryCallbackDocumentFailure.BINDING_MISMATCH)
            else if (!mapped.validDependencyContractTarget())
                Refinement.Rejected(QueryCallbackDocumentFailure.BINDING_MISMATCH)
            else Refinement.Refined(Unit)
        }
        is QueryCallbackBindingDocument.DeclaredInvoker -> mapped.admitSupply(supply.occurrence, basis)
        is QueryCallbackBindingDocument.Bound -> {
            if (!supply.occurrence.sameSite(mapped.invocationOccurrence))
                return Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)
            admitNestedMapping(mapped, basis)
        }
    }
}

private fun admitNestedMapping(
    bound: QueryCallbackBindingDocument.Bound,
    basis: ImpactSemanticBasisDocument,
): Refinement<Unit, QueryCallbackDocumentFailure> {
    if (DetachedVirtualFileUrl.parse(bound.invocation.callable.file.value) is Refinement.Refined)
        return Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)
    val owner =
        when (val admitted = bound.invocationOwner.admitOwner()) {
            is Refinement.Rejected -> return admitted
            is Refinement.Refined -> admitted.value
        }
    if (!owner.contains(bound.invocationOccurrence))
        return Refinement.Rejected(QueryCallbackDocumentFailure.INVOCATION_OWNER_MISMATCH)
    if (!bound.validCallableMapping(basis) || !bound.callable.declaration.contains(bound.parameter))
        return Refinement.Rejected(QueryCallbackDocumentFailure.BINDING_MISMATCH)
    if (
        bound.invocation.range.start != bound.invocationOccurrence.range.startInclusive ||
            bound.invocation.range.end != bound.invocationOccurrence.range.endExclusive
    )
        return Refinement.Rejected(QueryCallbackDocumentFailure.BINDING_MISMATCH)
    val signature =
        bound.callable.compilerTarget.compilerEvidence.signature as? CompilerCallableSignatureDocument
            ?: return Refinement.Rejected(QueryCallbackDocumentFailure.BINDING_MISMATCH)
    if (bound.position.value !in signature.valueParameters.values.indices)
        return Refinement.Rejected(QueryCallbackDocumentFailure.PARAMETER_POSITION_MISMATCH)
    return Refinement.Refined(Unit)
}

private fun QueryCallbackBindingDocument.DeferredDependency.admitDeferredInvocation(
    supply: QueryCallbackBodySupplyDocument.Invocation,
    basis: ImpactSemanticBasisDocument,
): Refinement<Unit, QueryCallbackDocumentFailure> {
    when (val admitted = this.admitExecution()) {
        is Refinement.Refined -> Unit
        is Refinement.Rejected -> return admitted
    }
    if (!this.owner.validDeclaration()) return Refinement.Rejected(QueryCallbackDocumentFailure.OWNER_BINDING_MISMATCH)
    val owner = this.owner.declaration
    return if (this.basis != basis || !supply.occurrence.sameSite(this.occurrence) || !owner.contains(this.occurrence))
        Refinement.Rejected(QueryCallbackDocumentFailure.BINDING_MISMATCH)
    else if (!this.validDeferredDependencyTarget()) Refinement.Rejected(QueryCallbackDocumentFailure.BINDING_MISMATCH)
    else Refinement.Refined(Unit)
}

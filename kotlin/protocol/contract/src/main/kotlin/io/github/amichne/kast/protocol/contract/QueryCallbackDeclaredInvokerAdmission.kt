package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement

/**
 * A declared invoker: the named owner contains the supplying call, the body lies inside it, and the body invokes
 * nothing itself. The scan is exhaustive, or incomplete with the contradiction that refuted the rule.
 */
internal fun admitDeclaredInvokerFlow(
    flow: QueryCallbackFlowDocument.Observed,
    binding: QueryCallbackBindingDocument.DeclaredInvoker,
): Refinement<Unit, QueryCallbackDocumentFailure> {
    if (binding.basis != flow.basis || !binding.occurrence.contains(flow.body.occurrence))
        return Refinement.Rejected(QueryCallbackDocumentFailure.BINDING_MISMATCH)
    when (val admitted = binding.admitOwnerAndRule()) {
        is Refinement.Refined -> Unit
        is Refinement.Rejected -> return admitted
    }
    if (!flow.admitsDeclaredInvokerScan() || flow.invocations.values.isNotEmpty())
        return Refinement.Rejected(QueryCallbackDocumentFailure.INVALID_SCAN_PROOF)
    return Refinement.Refined(Unit)
}

/** An owner's binding for a nested body: the same basis and supplying call, inside its named owner. */
internal fun QueryCallbackBindingDocument.DeclaredInvoker.admitSupply(
    supplied: RelationOccurrenceDocument,
    suppliedBasis: ImpactSemanticBasisDocument,
): Refinement<Unit, QueryCallbackDocumentFailure> =
    if (basis != suppliedBasis || !supplied.sameSite(occurrence))
        Refinement.Rejected(QueryCallbackDocumentFailure.BINDING_MISMATCH)
    else admitOwnerAndRule()

/** The owner is a valid named callable containing the supplying call, and the rule names a valid invoker. */
private fun QueryCallbackBindingDocument.DeclaredInvoker.admitOwnerAndRule():
    Refinement<Unit, QueryCallbackDocumentFailure> =
    when (val admitted = QueryCallbackBodyDocument.Named(owner).admitOwner()) {
        is Refinement.Rejected -> admitted
        is Refinement.Refined ->
            if (admitted.value.contains(occurrence) && validDeclaredInvoker()) Refinement.Refined(Unit)
            else Refinement.Rejected(QueryCallbackDocumentFailure.BINDING_MISMATCH)
    }

private fun QueryCallbackFlowDocument.Observed.admitsDeclaredInvokerScan(): Boolean =
    when (scan) {
        QueryCallbackInvocationScanDocument.EXHAUSTIVE -> obligations.values.isEmpty()
        QueryCallbackInvocationScanDocument.INCOMPLETE ->
            QueryCallbackFlowCauseDocument.DECLARED_EFFECT_CONTRADICTED in obligations.values
        QueryCallbackInvocationScanDocument.NOT_APPLICABLE -> false
    }

/** The rule names a function parameter in range, and the invoker it names is itself a function. */
internal fun QueryCallbackBindingDocument.DeclaredInvoker.validDeclaredInvoker(): Boolean {
    val signature = target.compilerEvidence.signature as? CompilerSignatureDocument.Function ?: return false
    return signature.supports(target.kind) &&
        position.value in signature.valueParameters.values.indices &&
        invoker.compilerEvidence.signature is CompilerSignatureDocument.Function &&
        invoker.compilerEvidence.signature.supports(invoker.kind)
}

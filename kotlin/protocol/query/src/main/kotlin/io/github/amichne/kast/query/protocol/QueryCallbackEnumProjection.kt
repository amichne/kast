package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.CallbackEvidenceClassDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractProvenanceDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyInvocationKindDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackExclusionReasonDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackFlowFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackNamedUnavailableCauseDocument
import io.github.amichne.kast.relation.contract.CallbackDependencyContractProvenance
import io.github.amichne.kast.relation.contract.CallbackDependencyInvocationKind
import io.github.amichne.kast.relation.contract.CallbackEvidenceClass
import io.github.amichne.kast.relation.contract.CallbackExclusionReason
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowFailure
import io.github.amichne.kast.relation.contract.CallbackInvocationScan
import io.github.amichne.kast.relation.contract.CallbackNamedCallUnavailableCause

internal fun CallbackDependencyContractProvenance.protocolCallbackDocument():
    QueryCallbackDependencyContractProvenanceDocument =
    when (this) {
        // The published provenance names the contract. The evidence class of a row states that an inline one is proof.
        CallbackDependencyContractProvenance.KOTLIN_BINARY_CONTRACT,
        CallbackDependencyContractProvenance.KOTLIN_INLINE_BINARY_CONTRACT ->
            QueryCallbackDependencyContractProvenanceDocument.BINARY_CONTRACT
        CallbackDependencyContractProvenance.KOTLIN_INLINE_PARAMETER ->
            QueryCallbackDependencyContractProvenanceDocument.INLINE_PARAMETER
        CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_INT_ARRAY_FOR_EACH ->
            QueryCallbackDependencyContractProvenanceDocument.REVIEWED_KOTLIN_2_4_10_INT_ARRAY_FOR_EACH
        CallbackDependencyContractProvenance.REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH ->
            QueryCallbackDependencyContractProvenanceDocument.REVIEWED_KOTLIN_2_4_10_ITERABLE_FOR_EACH
    }

internal fun CallbackEvidenceClass.protocolCallbackDocument(): CallbackEvidenceClassDocument =
    when (this) {
        CallbackEvidenceClass.INLINE_PARAMETER -> CallbackEvidenceClassDocument.INLINE_PARAMETER
        CallbackEvidenceClass.SCANNED_BODY -> CallbackEvidenceClassDocument.SCANNED_BODY
        CallbackEvidenceClass.REVIEWED_STANDARD_LIBRARY_CONTRACT ->
            CallbackEvidenceClassDocument.REVIEWED_STANDARD_LIBRARY_CONTRACT
        CallbackEvidenceClass.ASSERTED_CONTRACT -> CallbackEvidenceClassDocument.ASSERTED_CONTRACT
        CallbackEvidenceClass.DECLARED_RULE -> CallbackEvidenceClassDocument.DECLARED_RULE
    }

internal fun CallbackDependencyInvocationKind.protocolCallbackDocument():
    QueryCallbackDependencyInvocationKindDocument =
    when (this) {
        CallbackDependencyInvocationKind.EXACTLY_ONCE -> QueryCallbackDependencyInvocationKindDocument.EXACTLY_ONCE
        CallbackDependencyInvocationKind.AT_MOST_ONCE -> QueryCallbackDependencyInvocationKindDocument.AT_MOST_ONCE
        CallbackDependencyInvocationKind.AT_LEAST_ONCE -> QueryCallbackDependencyInvocationKindDocument.AT_LEAST_ONCE
        CallbackDependencyInvocationKind.ZERO_OR_MORE -> QueryCallbackDependencyInvocationKindDocument.ZERO_OR_MORE
        CallbackDependencyInvocationKind.UNKNOWN -> QueryCallbackDependencyInvocationKindDocument.UNKNOWN
    }

internal fun CallbackNamedCallUnavailableCause.protocolCallbackDocument(): QueryCallbackNamedUnavailableCauseDocument =
    when (this) {
        CallbackNamedCallUnavailableCause.UNRESOLVED_ARGUMENT_MAPPING ->
            QueryCallbackNamedUnavailableCauseDocument.UNRESOLVED_ARGUMENT_MAPPING
        CallbackNamedCallUnavailableCause.UNSUPPORTED_BOUNDARY ->
            QueryCallbackNamedUnavailableCauseDocument.UNSUPPORTED_BOUNDARY
    }

internal fun CallbackExclusionReason.protocolCallbackDocument(): QueryCallbackExclusionReasonDocument =
    when (this) {
        CallbackExclusionReason.NON_INLINE_ARGUMENT -> QueryCallbackExclusionReasonDocument.NON_INLINE_ARGUMENT
        CallbackExclusionReason.NOINLINE_ARGUMENT -> QueryCallbackExclusionReasonDocument.NOINLINE_ARGUMENT
        CallbackExclusionReason.CROSSINLINE_ARGUMENT -> QueryCallbackExclusionReasonDocument.CROSSINLINE_ARGUMENT
        CallbackExclusionReason.STORED_CALLBACK -> QueryCallbackExclusionReasonDocument.STORED_CALLBACK
        CallbackExclusionReason.RETURNED_CALLBACK -> QueryCallbackExclusionReasonDocument.RETURNED_CALLBACK
        CallbackExclusionReason.DEFAULT_PARAMETER -> QueryCallbackExclusionReasonDocument.DEFAULT_PARAMETER
    }

internal fun CallbackInvocationFlowCause.protocolCallbackDocument(): QueryCallbackFlowCauseDocument =
    when (this) {
        CallbackInvocationFlowCause.FINALLY_UNSUPPORTED -> QueryCallbackFlowCauseDocument.FINALLY_UNSUPPORTED
        CallbackInvocationFlowCause.ABRUPT_COMPLETION -> QueryCallbackFlowCauseDocument.ABRUPT_COMPLETION
        CallbackInvocationFlowCause.STORED_CALLBACK -> QueryCallbackFlowCauseDocument.STORED_CALLBACK
        CallbackInvocationFlowCause.RETURNED_CALLBACK -> QueryCallbackFlowCauseDocument.RETURNED_CALLBACK
        CallbackInvocationFlowCause.UNSUPPORTED_CALLBACK_SUPPLY ->
            QueryCallbackFlowCauseDocument.UNSUPPORTED_CALLBACK_SUPPLY
        CallbackInvocationFlowCause.ANONYMOUS_IDENTITY_UNAVAILABLE ->
            QueryCallbackFlowCauseDocument.ANONYMOUS_IDENTITY_UNAVAILABLE
        CallbackInvocationFlowCause.SUPPLIER_TARGET_MISMATCH -> QueryCallbackFlowCauseDocument.SUPPLIER_TARGET_MISMATCH
        CallbackInvocationFlowCause.SUPPLIER_INVOCATION_UNAVAILABLE ->
            QueryCallbackFlowCauseDocument.SUPPLIER_INVOCATION_UNAVAILABLE
        CallbackInvocationFlowCause.SUPPLIER_INVOCATION_MISMATCH ->
            QueryCallbackFlowCauseDocument.SUPPLIER_INVOCATION_MISMATCH
        CallbackInvocationFlowCause.SUPPLIER_BINDING_REJECTED ->
            QueryCallbackFlowCauseDocument.SUPPLIER_BINDING_REJECTED
        CallbackInvocationFlowCause.SUPPLIER_ARGUMENT_UNAVAILABLE ->
            QueryCallbackFlowCauseDocument.SUPPLIER_ARGUMENT_UNAVAILABLE
        CallbackInvocationFlowCause.UNRESOLVED_ARGUMENT_MAPPING ->
            QueryCallbackFlowCauseDocument.UNRESOLVED_ARGUMENT_MAPPING
        CallbackInvocationFlowCause.UNRESOLVED_PARAMETER_REFERENCE ->
            QueryCallbackFlowCauseDocument.UNRESOLVED_PARAMETER_REFERENCE
        CallbackInvocationFlowCause.EXTERNAL_CALLABLE -> QueryCallbackFlowCauseDocument.EXTERNAL_CALLABLE
        CallbackInvocationFlowCause.OUTSIDE_DOMAIN -> QueryCallbackFlowCauseDocument.OUTSIDE_DOMAIN
        CallbackInvocationFlowCause.DEPENDENCY_DEFERRED_MODEL_UNPROVEN ->
            QueryCallbackFlowCauseDocument.DEPENDENCY_DEFERRED_MODEL_UNPROVEN
        CallbackInvocationFlowCause.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN ->
            QueryCallbackFlowCauseDocument.DEPENDENCY_CONTRACT_EFFECT_UNPROVEN
        CallbackInvocationFlowCause.DEPENDENCY_BINARY_UNAVAILABLE ->
            QueryCallbackFlowCauseDocument.DEPENDENCY_BINARY_UNAVAILABLE
        CallbackInvocationFlowCause.DEPENDENCY_BINARY_CHANGED ->
            QueryCallbackFlowCauseDocument.DEPENDENCY_BINARY_CHANGED
        CallbackInvocationFlowCause.DEPENDENCY_TARGET_UNAVAILABLE ->
            QueryCallbackFlowCauseDocument.DEPENDENCY_TARGET_UNAVAILABLE
        CallbackInvocationFlowCause.PARAMETER_ESCAPES -> QueryCallbackFlowCauseDocument.PARAMETER_ESCAPES
        CallbackInvocationFlowCause.CALLBACK_CYCLE -> QueryCallbackFlowCauseDocument.CALLBACK_CYCLE
        CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION ->
            QueryCallbackFlowCauseDocument.NESTED_CALLBACK_EXECUTION
        CallbackInvocationFlowCause.NO_INVOCATION_PROVEN -> QueryCallbackFlowCauseDocument.NO_INVOCATION_PROVEN
        CallbackInvocationFlowCause.UNIMPLEMENTED_CALLEE -> QueryCallbackFlowCauseDocument.UNIMPLEMENTED_CALLEE
        CallbackInvocationFlowCause.OVERRIDABLE_CALLEE -> QueryCallbackFlowCauseDocument.OVERRIDABLE_CALLEE
        CallbackInvocationFlowCause.WORK_LIMIT_REACHED -> QueryCallbackFlowCauseDocument.WORK_LIMIT_REACHED
        CallbackInvocationFlowCause.TIME_LIMIT_REACHED -> QueryCallbackFlowCauseDocument.TIME_LIMIT_REACHED
        CallbackInvocationFlowCause.RESULT_LIMIT_REACHED -> QueryCallbackFlowCauseDocument.RESULT_LIMIT_REACHED
        CallbackInvocationFlowCause.BYTE_LIMIT_REACHED -> QueryCallbackFlowCauseDocument.BYTE_LIMIT_REACHED
        CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED ->
            QueryCallbackFlowCauseDocument.DECLARED_EFFECT_CONTRADICTED
    }

internal fun CallbackInvocationFlowFailure.protocolCallbackDocument(): QueryCallbackFlowFailureDocument =
    when (this) {
        CallbackInvocationFlowFailure.INVALID_SCAN_PROOF -> QueryCallbackFlowFailureDocument.INVALID_SCAN_PROOF
        CallbackInvocationFlowFailure.INVALID_DEPENDENCY_CONTRACT ->
            QueryCallbackFlowFailureDocument.INVALID_DEPENDENCY_CONTRACT
        CallbackInvocationFlowFailure.INVALID_FORWARDING_PATH ->
            QueryCallbackFlowFailureDocument.INVALID_FORWARDING_PATH
        CallbackInvocationFlowFailure.OWNER_BINDING_MISMATCH -> QueryCallbackFlowFailureDocument.OWNER_BINDING_MISMATCH
        CallbackInvocationFlowFailure.DUPLICATE_OWNER_BINDING ->
            QueryCallbackFlowFailureDocument.DUPLICATE_OWNER_BINDING
        CallbackInvocationFlowFailure.BASIS_MISMATCH -> QueryCallbackFlowFailureDocument.BASIS_MISMATCH
        CallbackInvocationFlowFailure.BODY_OUTSIDE_ARGUMENT -> QueryCallbackFlowFailureDocument.BODY_OUTSIDE_ARGUMENT
        CallbackInvocationFlowFailure.PARAMETER_OUTSIDE_CALLABLE ->
            QueryCallbackFlowFailureDocument.PARAMETER_OUTSIDE_CALLABLE
        CallbackInvocationFlowFailure.INVALID_PARAMETER_POSITION ->
            QueryCallbackFlowFailureDocument.INVALID_PARAMETER_POSITION
        CallbackInvocationFlowFailure.INVOCATION_OUTSIDE_CALLABLE ->
            QueryCallbackFlowFailureDocument.INVOCATION_OUTSIDE_CALLABLE
        CallbackInvocationFlowFailure.INVOCATION_OUTSIDE_OWNER ->
            QueryCallbackFlowFailureDocument.INVOCATION_OUTSIDE_OWNER
        CallbackInvocationFlowFailure.UNBOUND_INVOCATION -> QueryCallbackFlowFailureDocument.UNBOUND_INVOCATION
        CallbackInvocationFlowFailure.DUPLICATE_INVOCATION -> QueryCallbackFlowFailureDocument.DUPLICATE_INVOCATION
        CallbackInvocationFlowFailure.MISSING_OBLIGATION -> QueryCallbackFlowFailureDocument.MISSING_OBLIGATION
        CallbackInvocationFlowFailure.UNSUPPORTED_CALLABLE_TRANSFER ->
            QueryCallbackFlowFailureDocument.UNSUPPORTED_CALLABLE_TRANSFER
        CallbackInvocationFlowFailure.INVALID_CALLABLE_TRANSFER_PATH ->
            QueryCallbackFlowFailureDocument.INVALID_CALLABLE_TRANSFER_PATH
        CallbackInvocationFlowFailure.CALLABLE_TRANSFER_BINDING_MISMATCH ->
            QueryCallbackFlowFailureDocument.CALLABLE_TRANSFER_BINDING_MISMATCH
        CallbackInvocationFlowFailure.INVOCATION_OUTSIDE_SUPPLYING_OWNER ->
            QueryCallbackFlowFailureDocument.INVOCATION_OUTSIDE_SUPPLYING_OWNER
    }

internal fun CallbackInvocationScan.protocolCallbackDocument(): QueryCallbackInvocationScanDocument =
    when (this) {
        CallbackInvocationScan.EXHAUSTIVE -> QueryCallbackInvocationScanDocument.EXHAUSTIVE
        CallbackInvocationScan.INCOMPLETE -> QueryCallbackInvocationScanDocument.INCOMPLETE
        CallbackInvocationScan.NOT_APPLICABLE -> QueryCallbackInvocationScanDocument.NOT_APPLICABLE
    }

/** Relation-owned set identities re-enter the protocol primitives; a rejection is a projection defect. */
internal fun io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleIdentity.protocolRuleReference():
    io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument? {
    val set =
        io.github.amichne.kast.protocol.contract.DeclaredEffectSetIdDocument.parse(set.value).refinedOrNull()
            ?: return null
    val version =
        io.github.amichne.kast.protocol.contract.DeclaredEffectSetVersionDocument.parse(version.value).refinedOrNull()
            ?: return null
    val digest =
        io.github.amichne.kast.protocol.contract.DeclaredEffectSetDigest.parse(digest.value).refinedOrNull()
            ?: return null
    val rule =
        io.github.amichne.kast.protocol.contract.CallbackEffectRuleIdDocument.parse(rule.value).refinedOrNull()
            ?: return null
    return io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleReferenceDocument(
        set,
        version,
        digest,
        rule,
    )
}

private fun <Value> io.github.amichne.kast.kernel.Refinement<Value, *>.refinedOrNull(): Value? =
    when (this) {
        is io.github.amichne.kast.kernel.Refinement.Refined -> value
        is io.github.amichne.kast.kernel.Refinement.Rejected -> null
    }

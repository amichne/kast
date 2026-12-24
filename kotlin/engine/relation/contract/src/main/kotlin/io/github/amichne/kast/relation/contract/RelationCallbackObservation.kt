package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.workspace.contract.SemanticReadAuthority

/** Proven named-call ownership policy; it says nothing about whether the callback executes. */
enum class CallbackExclusionReason {
    NON_INLINE_ARGUMENT,
    NOINLINE_ARGUMENT,
    CROSSINLINE_ARGUMENT,
    STORED_CALLBACK,
    RETURNED_CALLBACK,
    DEFAULT_PARAMETER,
}

enum class RelationCallbackObservationFailure {
    MEANING_MISMATCH,
    SUBJECT_MISMATCH,
    OCCURRENCE_OUTSIDE_CALLBACK,
    CALLBACK_OUTSIDE_LEXICAL_OWNER,
    FLOW_IDENTITY_MISMATCH,
    RESULT_PROJECTION_MISMATCH,
}

enum class CallbackNamedCallUnavailableCause {
    UNRESOLVED_ARGUMENT_MAPPING,
    UNSUPPORTED_BOUNDARY,
}

sealed interface CallbackNamedCallPolicy {
    data object AdmittedDirect : CallbackNamedCallPolicy

    data object AdmittedInline : CallbackNamedCallPolicy

    data class Unavailable(val cause: CallbackNamedCallUnavailableCause) : CallbackNamedCallPolicy

    data class Excluded(val reason: CallbackExclusionReason, val boundary: RelationOccurrence) : CallbackNamedCallPolicy
}

/** Exact callback invocation, lexical containment, named-call policy and independently proved flow. */
@ConsistentCopyVisibility
data class RelationCallbackObservation
private constructor(
    val subject: RelationEndpointFingerprint,
    val basis: SemanticReadAuthority,
    val requestedDomain: RelationSearchBoundary,
    val effectiveDomain: RelationScopeFingerprint,
    val meaning: RelationMeaning.CallEdge,
    val occurrence: RelationOccurrence,
    val target: CompilerGroundedSymbolEvidence,
    val lexicalOwner: CompilerGroundedSymbolEvidence,
    val callbackBody: RelationOccurrence,
    val policy: CallbackNamedCallPolicy,
    val flow: CallbackInvocationFlowRead,
    val resultProjection: CallbackResultProjection,
) : Comparable<RelationCallbackObservation> {
    val retainedBytes: Long =
        4096L
            .addBytes(
                canonicalProjection(CanonicalMaterial.build { append(flow.localCanonicalProjection()) })
                    .utf8Size()
                    .multiplyBytes(4)
            )
            .addBytes(
                when (val observed = flow) {
                    is CallbackInvocationFlowRead.Observed -> observed.flow.retainedBytes
                    is CallbackInvocationFlowRead.Immutable -> observed.flow.retainedBytes
                    is CallbackInvocationFlowRead.Unavailable,
                    is CallbackInvocationFlowRead.ContractRejected -> 256L
                }
            )

    fun belongsTo(request: RelationRequest): Boolean =
        subject == request.subject.fingerprint &&
            basis == request.subject.lease &&
            requestedDomain == request.boundary &&
            effectiveDomain == request.scopeFingerprint &&
            meaning == request.meaning

    /**
     * An admitted call supports the lexical fact of its owner. A proven callback edge supports the fact that has the
     * source, the target and the attribution of [callbackRow]; no other fact.
     */
    fun supportsNamedFact(fact: RelationFact): Boolean {
        val same =
            fact.subject.fingerprint == subject &&
                fact.authority == basis.identity &&
                fact.meaning == meaning &&
                fact.occurrence == occurrence &&
                fact.target.matches(target)
        if (!same) return false
        return when (policy) {
            CallbackNamedCallPolicy.AdmittedInline,
            CallbackNamedCallPolicy.AdmittedDirect ->
                fact.attribution == RelationCallerAttribution.Lexical && fact.source.matches(lexicalOwner)
            is CallbackNamedCallPolicy.Excluded ->
                when (val row = callbackRow()) {
                    is CallbackRow.Named -> fact.attribution == row.attribution && fact.source.matches(row.source)
                    CallbackRow.AlreadyNamed,
                    is CallbackRow.None -> false
                }
            is CallbackNamedCallPolicy.Unavailable -> false
        }
    }

    override fun compareTo(other: RelationCallbackObservation): Int =
        canonicalProjection().compareTo(other.canonicalProjection())

    fun canonicalProjection(): CanonicalMaterial = canonicalProjection(flow.canonicalProjection())

    private fun canonicalProjection(flowProjection: CanonicalMaterial): CanonicalMaterial = CanonicalMaterial.build {
        append(subject.value).append('\u0000')
        append(effectiveDomain.value).append('\u0000')
        append(meaning.toString()).append('\u0000')
        append(occurrence.file.stableValue).append('\u0000')
        append(occurrence.range.toString()).append('\u0000')
        append(target.file.stableValue).append('\u0000')
        append(target.range.toString()).append('\u0000')
        append(target.compilerIdentity.value).append('\u0000')
        append(lexicalOwner.file.stableValue).append('\u0000')
        append(lexicalOwner.range.toString()).append('\u0000')
        append(lexicalOwner.compilerIdentity.value).append('\u0000')
        append(callbackBody.range.toString()).append('\u0000')
        append(policy.canonicalProjection()).append('\u0000')
        append(flowProjection).append('\u0000')
        append(resultProjection.canonicalProjection())
    }

    companion object {
        /** Native boundary must first confirm target and excluded callback ownership through K2. */
        fun fromNativeBoundary(
            request: RelationRequest,
            occurrence: RelationOccurrence,
            target: CompilerGroundedSymbolEvidence,
            lexicalOwner: CompilerGroundedSymbolEvidence,
            callbackBody: RelationOccurrence,
            policy: CallbackNamedCallPolicy,
            flow: CallbackInvocationFlowRead,
            resultProjection: CallbackResultProjection,
        ): Refinement<RelationCallbackObservation, RelationCallbackObservationFailure> {
            val meaning =
                request.meaning as? RelationMeaning.CallEdge
                    ?: return Refinement.Rejected(RelationCallbackObservationFailure.MEANING_MISMATCH)
            val subject =
                when (meaning) {
                    RelationMeaning.Callers -> target
                    RelationMeaning.Callees -> lexicalOwner
                }
            return when {
                !request.subject.matches(subject) ->
                    Refinement.Rejected(RelationCallbackObservationFailure.SUBJECT_MISMATCH)
                occurrence.file != callbackBody.file || !callbackBody.range.containsValueRange(occurrence.range) ->
                    Refinement.Rejected(RelationCallbackObservationFailure.OCCURRENCE_OUTSIDE_CALLBACK)
                callbackBody.file != lexicalOwner.file || !lexicalOwner.range.containsValueRange(callbackBody.range) ->
                    Refinement.Rejected(RelationCallbackObservationFailure.CALLBACK_OUTSIDE_LEXICAL_OWNER)
                policy is CallbackNamedCallPolicy.Excluded &&
                    (policy.boundary.file != callbackBody.file ||
                        !policy.boundary.range.containsValueRange(callbackBody.range) ||
                        !lexicalOwner.range.containsValueRange(policy.boundary.range)) ->
                    Refinement.Rejected(RelationCallbackObservationFailure.CALLBACK_OUTSIDE_LEXICAL_OWNER)
                !flow.matchesCallback(request, callbackBody) ->
                    Refinement.Rejected(RelationCallbackObservationFailure.FLOW_IDENTITY_MISMATCH)
                !resultProjection.admitsCallback(request, occurrence, target, flow) ->
                    Refinement.Rejected(RelationCallbackObservationFailure.RESULT_PROJECTION_MISMATCH)
                else ->
                    Refinement.Refined(
                        RelationCallbackObservation(
                            request.subject.fingerprint,
                            request.subject.lease,
                            request.boundary,
                            request.scopeFingerprint,
                            meaning,
                            occurrence,
                            target,
                            lexicalOwner,
                            callbackBody,
                            policy,
                            flow,
                            resultProjection,
                        )
                    )
            }
        }
    }

    fun projectResult(
        request: RelationRequest,
        projection: CallbackResultProjection,
    ): Refinement<RelationCallbackObservation, RelationCallbackObservationFailure> =
        if (belongsTo(request) && projection.admitsCallback(request, occurrence, target, flow))
            Refinement.Refined(copy(resultProjection = projection))
        else Refinement.Rejected(RelationCallbackObservationFailure.RESULT_PROJECTION_MISMATCH)
}

private fun CallbackResultProjection.admitsCallback(
    request: RelationRequest,
    occurrence: RelationOccurrence,
    target: CompilerGroundedSymbolEvidence,
    flow: CallbackInvocationFlowRead,
): Boolean =
    when (this) {
        is CallbackResultProjection.Admitted ->
            membership.belongsTo(request) && membership.supportsCallback(request.meaning, occurrence, target, flow)
        is CallbackResultProjection.Unproven -> true
    }

private fun RelationEndpoint.matches(evidence: CompilerGroundedSymbolEvidence): Boolean =
    file == evidence.file && range == evidence.range && compilerIdentity == evidence.compilerIdentity

private fun CallbackInvocationFlowRead.matchesCallback(
    request: RelationRequest,
    callback: RelationOccurrence,
): Boolean =
    when (this) {
        is CallbackInvocationFlowRead.Immutable ->
            flow.basis == request.subject.lease.identity &&
                flow.origin is ImmutableCallbackValueOrigin.Anonymous &&
                flow.origin.file == callback.file &&
                flow.origin.range == callback.range
        is CallbackInvocationFlowRead.Observed ->
            flow.basis == request.subject.lease.identity &&
                flow.body.file == callback.file &&
                flow.body.range == callback.range
        is CallbackInvocationFlowRead.Unavailable,
        is CallbackInvocationFlowRead.ContractRejected -> true
    }

private fun CallbackNamedCallPolicy.canonicalProjection(): String =
    when (this) {
        CallbackNamedCallPolicy.AdmittedDirect -> "ADMITTED_DIRECT"
        CallbackNamedCallPolicy.AdmittedInline -> "ADMITTED_INLINE"
        is CallbackNamedCallPolicy.Excluded -> "EXCLUDED:${reason.name}:${boundary.file.stableValue}:${boundary.range}"
        is CallbackNamedCallPolicy.Unavailable -> "UNAVAILABLE:${cause.name}"
    }

private fun CallbackInvocationFlowRead.localCanonicalProjection(): String =
    when (this) {
        is CallbackInvocationFlowRead.Observed -> "OBSERVED"
        is CallbackInvocationFlowRead.Immutable -> "IMMUTABLE"
        is CallbackInvocationFlowRead.Unavailable -> "UNAVAILABLE:${cause.name}"
        is CallbackInvocationFlowRead.ContractRejected -> "CONTRACT_REJECTED:${cause.name}"
    }

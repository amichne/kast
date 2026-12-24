package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphBoundaryDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphCauseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackGraphSubjectDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackObservationOrigin
import io.github.amichne.kast.protocol.contract.SourceRangeDocument
import io.github.amichne.kast.query.contract.QueryRelationObservation
import io.github.amichne.kast.query.contract.QueryWalkObservation
import io.github.amichne.kast.relation.contract.CompleteCallbackCallerAccount
import io.github.amichne.kast.relation.contract.CompleteCallbackSourceRelation
import io.github.amichne.kast.relation.contract.CompleteNamedCallbackSourceReference
import io.github.amichne.kast.relation.contract.RelationCallbackObservation
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.admitCallbackWorkspace

internal fun callbackProof(
    relations: List<QueryRelationObservation>,
    walks: List<QueryWalkObservation>,
    completion: QueryCallbackCompletion,
): Refinement<Unit, QueryCompletionFailure> {
    relations.forEachIndexed { group, relation ->
        when (
            val proof =
                callbackGroupProof(
                    relation.callbackObservations,
                    relation.callableObservations,
                    QueryCallbackObservationOrigin.RELATION,
                    group,
                    completion,
                )
        ) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return proof
        }
    }
    walks.forEachIndexed { group, walk ->
        when (
            val proof =
                callbackGroupProof(
                    walk.callbackObservations.map { it.observation },
                    walk.callableObservations.map { it.observation },
                    QueryCallbackObservationOrigin.WALK,
                    group,
                    completion,
                )
        ) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected -> return proof
        }
    }
    return Refinement.Refined(Unit)
}

private fun callbackGroupProof(
    callbacks: List<RelationCallbackObservation>,
    callables: List<io.github.amichne.kast.relation.contract.RelationCallableObservation>,
    origin: QueryCallbackObservationOrigin,
    group: Int,
    completion: QueryCallbackCompletion,
): Refinement<Unit, QueryCompletionFailure> {
    callables.forEachIndexed { position, value ->
        when (val proof = value.callableProof(completion)) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected ->
                return callbackRejected(
                    proof.failure,
                    origin,
                    group,
                    position,
                    QueryCallbackGraphSubjectDocument.Callable(value.occurrence.graphLocation()),
                )
        }
    }
    callbacks.forEachIndexed { position, observation ->
        val source =
            when (completion) {
                QueryCallbackCompletion.INVOCATION_GRAPH -> CompleteCallbackCallerAccount.admit(observation)
                QueryCallbackCompletion.SOURCE_RELATIONSHIPS -> CompleteCallbackSourceRelation.admit(observation)
            }
        when (val admitted = source) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected ->
                return when (val projected = admitted.failure.protocolGraphCause()) {
                    is Refinement.Refined ->
                        callbackRejected(projected.value, origin, group, position, observation.graphSubject())
                    is Refinement.Rejected ->
                        callbackRejected(
                            QueryCallbackGraphCauseDocument.InvalidGraphFailure(projected.failure),
                            origin,
                            group,
                            position,
                            observation.graphSubject(),
                        )
                }
        }
        when (val admitted = observation.resultProjection.projectionProof()) {
            is Refinement.Refined -> Unit
            is Refinement.Rejected ->
                return callbackRejected(admitted.failure, origin, group, position, observation.graphSubject())
        }
    }
    return Refinement.Refined(Unit)
}

private fun callbackRejected(
    cause: QueryCallbackGraphCauseDocument,
    origin: QueryCallbackObservationOrigin,
    group: Int,
    position: Int,
    subject: QueryCallbackGraphSubjectDocument,
) =
    Refinement.Rejected(
        QueryCompletionFailure.Callback(
            QueryCallbackGraphFailureDocument(cause, origin, queryPosition(group), queryPosition(position), subject)
        )
    )

private fun RelationCallbackObservation.graphSubject() =
    QueryCallbackGraphSubjectDocument.Callback(occurrence.graphLocation(), callbackBody.graphLocation())

private fun RelationOccurrence.graphLocation() =
    QueryCallbackGraphBoundaryDocument.from(
        ProtocolText.parse(file.stableValue).required(),
        SourceRangeDocument.create(queryPosition(range.startInclusive), queryPosition(range.endExclusive)).required(),
    )

private fun io.github.amichne.kast.relation.contract.NamedCallbackReferenceFlow.Unavailable.namedReferenceFailure():
    QueryCallbackGraphCauseDocument {
    if (causes.size == 1) return QueryCallbackGraphCauseDocument.Unavailable(cause.protocolCallbackDocument())
    return when (
        val projected =
            io.github.amichne.kast.protocol.contract.QueryCallbackGraphObligationsDocument.from(
                causes.map { it.protocolCallbackDocument() }.sortedBy { it.ordinal }
            )
    ) {
        is Refinement.Refined ->
            QueryCallbackGraphCauseDocument.Unresolved(
                projected.value,
                io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument.INCOMPLETE,
            )
        is Refinement.Rejected ->
            QueryCallbackGraphCauseDocument.InvalidGraphFailure(
                io.github.amichne.kast.protocol.contract.QueryCallbackGraphProjectionFailureDocument
                    .NON_CANONICAL_NATIVE_OBLIGATIONS
            )
    }
}

private fun io.github.amichne.kast.relation.contract.RelationCallableTarget.callableProof():
    Refinement<Unit, QueryCallbackGraphCauseDocument> =
    when (this) {
        is io.github.amichne.kast.relation.contract.RelationCallableTarget.UnavailableSupply ->
            when (
                val obligations =
                    io.github.amichne.kast.protocol.contract.QueryCallbackGraphObligationsDocument.from(
                        evidence.causes.sortedBy { it.ordinal }.map { it.protocolCallbackDocument() }
                    )
            ) {
                is Refinement.Refined ->
                    Refinement.Rejected(
                        QueryCallbackGraphCauseDocument.Unresolved(
                            obligations.value,
                            io.github.amichne.kast.protocol.contract.QueryCallbackInvocationScanDocument.INCOMPLETE,
                        )
                    )
                is Refinement.Rejected ->
                    Refinement.Rejected(
                        QueryCallbackGraphCauseDocument.InvalidGraphFailure(
                            io.github.amichne.kast.protocol.contract.QueryCallbackGraphProjectionFailureDocument
                                .NON_CANONICAL_NATIVE_OBLIGATIONS
                        )
                    )
            }
        is io.github.amichne.kast.relation.contract.RelationCallableTarget.DirectInvocations,
        is io.github.amichne.kast.relation.contract.RelationCallableTarget.CallbackSupplies -> Refinement.Refined(Unit)
        is io.github.amichne.kast.relation.contract.RelationCallableTarget.UnavailableReference ->
            Refinement.Rejected(QueryCallbackGraphCauseDocument.Unavailable(cause.protocolCallbackDocument()))
        is io.github.amichne.kast.relation.contract.RelationCallableTarget.NamedReference -> reference.flow.namedProof()
        is io.github.amichne.kast.relation.contract.RelationCallableTarget.ParameterInvocation ->
            when (val proof = suppliers) {
                is io.github.amichne.kast.relation.contract.CallbackSupplierInventoryEvidence.Exhaustive ->
                    Refinement.Refined(Unit)
                is io.github.amichne.kast.relation.contract.CallbackSupplierInventoryEvidence.Unavailable ->
                    Refinement.Rejected(
                        QueryCallbackGraphCauseDocument.Unavailable(proof.cause.protocolCallbackDocument())
                    )
            }
        is io.github.amichne.kast.relation.contract.RelationCallableTarget.SourceLess ->
            Refinement.Rejected(QueryCallbackGraphCauseDocument.CallableValueUnproven)
    }

private fun io.github.amichne.kast.relation.contract.NamedCallbackReferenceFlow.namedProof():
    Refinement<Unit, QueryCallbackGraphCauseDocument> =
    when (this) {
        is io.github.amichne.kast.relation.contract.NamedCallbackReferenceFlow.ReviewedSupply,
        is io.github.amichne.kast.relation.contract.NamedCallbackReferenceFlow.Supplied,
        is io.github.amichne.kast.relation.contract.NamedCallbackReferenceFlow.Direct -> Refinement.Refined(Unit)
        is io.github.amichne.kast.relation.contract.NamedCallbackReferenceFlow.Unavailable ->
            Refinement.Rejected(namedReferenceFailure())
        is io.github.amichne.kast.relation.contract.NamedCallbackReferenceFlow.Immutable -> flow.immutableProof()
    }

private fun io.github.amichne.kast.relation.contract.ImmutableCallbackInvocationFlow.immutableProof():
    Refinement<Unit, QueryCallbackGraphCauseDocument> {
    if (obligations.isNotEmpty())
        return when (
            val projected =
                io.github.amichne.kast.relation.contract.StaticCallbackGraphFailure.ImmutableUnresolved(this)
                    .protocolGraphCause()
        ) {
            is Refinement.Refined -> Refinement.Rejected(projected.value)
            is Refinement.Rejected ->
                Refinement.Rejected(QueryCallbackGraphCauseDocument.InvalidGraphFailure(projected.failure))
        }
    return if (scan == io.github.amichne.kast.relation.contract.CallbackInvocationScan.EXHAUSTIVE)
        Refinement.Refined(Unit)
    else Refinement.Rejected(QueryCallbackGraphCauseDocument.IncompleteScan)
}

/** The proof that completion requires of one callable observation; the callers summary names it per reference. */
internal fun io.github.amichne.kast.relation.contract.RelationCallableObservation.callableProof(
    completion: QueryCallbackCompletion
): Refinement<Unit, QueryCallbackGraphCauseDocument> =
    when (completion) {
        QueryCallbackCompletion.INVOCATION_GRAPH -> callableInvocationProof()
        QueryCallbackCompletion.SOURCE_RELATIONSHIPS ->
            when (target) {
                is io.github.amichne.kast.relation.contract.RelationCallableTarget.NamedReference -> namedSourceProof()
                is io.github.amichne.kast.relation.contract.RelationCallableTarget.DirectInvocations,
                is io.github.amichne.kast.relation.contract.RelationCallableTarget.CallbackSupplies,
                is io.github.amichne.kast.relation.contract.RelationCallableTarget.UnavailableSupply,
                is io.github.amichne.kast.relation.contract.RelationCallableTarget.UnavailableReference,
                is io.github.amichne.kast.relation.contract.RelationCallableTarget.ParameterInvocation,
                is io.github.amichne.kast.relation.contract.RelationCallableTarget.SourceLess ->
                    callableInvocationProof()
            }
    }

private fun io.github.amichne.kast.relation.contract.RelationCallableObservation.namedSourceProof():
    Refinement<Unit, QueryCallbackGraphCauseDocument> =
    when (val admitted = CompleteNamedCallbackSourceReference.admit(this)) {
        is Refinement.Refined -> Refinement.Refined(Unit)
        is Refinement.Rejected ->
            when (val projected = admitted.failure.protocolGraphCause()) {
                is Refinement.Refined -> Refinement.Rejected(projected.value)
                is Refinement.Rejected ->
                    Refinement.Rejected(QueryCallbackGraphCauseDocument.InvalidGraphFailure(projected.failure))
            }
    }

private fun io.github.amichne.kast.relation.contract.RelationCallableObservation.callableInvocationProof():
    Refinement<Unit, QueryCallbackGraphCauseDocument> {
    when (val complete = target.callableProof()) {
        is Refinement.Rejected -> return complete
        is Refinement.Refined -> Unit
    }
    val projection =
        when (val target = target) {
            is io.github.amichne.kast.relation.contract.RelationCallableTarget.NamedReference ->
                target.resultProjection.projectionProof()
            is io.github.amichne.kast.relation.contract.RelationCallableTarget.ParameterInvocation ->
                target.resultProjection.projectionProof()
            is io.github.amichne.kast.relation.contract.RelationCallableTarget.DirectInvocations,
            is io.github.amichne.kast.relation.contract.RelationCallableTarget.CallbackSupplies,
            is io.github.amichne.kast.relation.contract.RelationCallableTarget.UnavailableSupply,
            is io.github.amichne.kast.relation.contract.RelationCallableTarget.UnavailableReference,
            is io.github.amichne.kast.relation.contract.RelationCallableTarget.SourceLess -> Refinement.Refined(Unit)
        }
    when (projection) {
        is Refinement.Refined -> Unit
        is Refinement.Rejected -> return projection
    }
    return when (val admitted = admitCallbackWorkspace()) {
        is Refinement.Refined -> admitted
        is Refinement.Rejected ->
            when (val projected = admitted.failure.protocolGraphCause()) {
                is Refinement.Refined -> Refinement.Rejected(projected.value)
                is Refinement.Rejected ->
                    Refinement.Rejected(QueryCallbackGraphCauseDocument.InvalidGraphFailure(projected.failure))
            }
    }
}

private fun io.github.amichne.kast.relation.contract.CallbackResultProjection.projectionProof():
    Refinement<Unit, QueryCallbackGraphCauseDocument> =
    when (this) {
        is io.github.amichne.kast.relation.contract.CallbackResultProjection.Admitted -> Refinement.Refined(Unit)
        is io.github.amichne.kast.relation.contract.CallbackResultProjection.Unproven ->
            Refinement.Rejected(QueryCallbackGraphCauseDocument.Unavailable(cause.protocolCallbackDocument()))
    }

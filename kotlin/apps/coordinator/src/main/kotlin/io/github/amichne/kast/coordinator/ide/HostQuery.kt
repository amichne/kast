package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CanonicalOperation
import io.github.amichne.kast.protocol.contract.ModelInputRevision
import io.github.amichne.kast.protocol.wire.presentation.CanonicalJsonDocument
import io.github.amichne.kast.protocol.wire.presentation.HostedRequestEffect
import io.github.amichne.kast.protocol.wire.presentation.PreparedOperationRequest
import io.github.amichne.kast.protocol.wire.presentation.ProjectedOperationOutcome

@kotlinx.serialization.Serializable
enum class HostFailure {
    CONFIGURATION_REJECTED,
    INVALID_REQUEST,
    HOST_UNAVAILABLE,
    DESCRIPTOR_REJECTED,
    COMPATIBILITY_REJECTED,
    RESPONSE_REJECTED,
    REQUEST_TOO_LARGE,
    DEADLINE_EXCEEDED,
    TRANSPORT_REJECTED,
    SCHEMA_UNAVAILABLE,
    OPERATION_UNSUPPORTED,
    APPROVAL_REQUIRED,
    APPROVAL_REJECTED,
}

sealed interface HostOperation {
    data object Status : HostOperation

    /** An operation that reads the imported Gradle model and changes nothing, so that it can be sent again. */
    sealed interface ModelReader : HostOperation

    sealed interface Change : HostOperation {
        val request: PreparedOperationRequest
    }

    class Plan private constructor(override val request: PreparedOperationRequest) : Change, ModelReader {
        companion object {
            fun admit(request: PreparedOperationRequest): Refinement<Plan, HostFailure> =
                when (val demand = request.hostedEffect) {
                    is HostedRequestEffect.ChangePlan ->
                        if (request.operation == CanonicalOperation.CHANGE_PLAN) {
                            Refinement.Refined(Plan(request))
                        } else Refinement.Rejected(HostFailure.OPERATION_UNSUPPORTED)
                    is HostedRequestEffect.ChangeApply,
                    HostedRequestEffect.ChangeCleanup,
                    is HostedRequestEffect.ChangeRecover,
                    HostedRequestEffect.ChangeRestore,
                    is HostedRequestEffect.Operation,
                    is HostedRequestEffect.QueryRun -> Refinement.Rejected(HostFailure.OPERATION_UNSUPPORTED)
                }
        }
    }

    /** The Host finds the edit in its records, so no plan identity correlates the call. */
    class Restore private constructor(override val request: PreparedOperationRequest) : Change, ModelReader {
        companion object {
            fun admit(request: PreparedOperationRequest): Refinement<Restore, HostFailure> =
                when (request.hostedEffect) {
                    HostedRequestEffect.ChangeRestore -> Refinement.Refined(Restore(request))
                    HostedRequestEffect.ChangeCleanup,
                    is HostedRequestEffect.ChangePlan,
                    is HostedRequestEffect.ChangeApply,
                    is HostedRequestEffect.ChangeRecover,
                    is HostedRequestEffect.QueryRun,
                    is HostedRequestEffect.Operation -> Refinement.Rejected(HostFailure.OPERATION_UNSUPPORTED)
                }
        }
    }

    /** The Host inspects and writes in one call, so no plan identity correlates it. */
    class Cleanup private constructor(override val request: PreparedOperationRequest) : Change, ModelReader {
        companion object {
            fun admit(request: PreparedOperationRequest): Refinement<Cleanup, HostFailure> =
                when (request.hostedEffect) {
                    HostedRequestEffect.ChangeCleanup -> Refinement.Refined(Cleanup(request))
                    HostedRequestEffect.ChangeRestore,
                    is HostedRequestEffect.ChangePlan,
                    is HostedRequestEffect.ChangeApply,
                    is HostedRequestEffect.ChangeRecover,
                    is HostedRequestEffect.QueryRun,
                    is HostedRequestEffect.Operation -> Refinement.Rejected(HostFailure.OPERATION_UNSUPPORTED)
                }
        }
    }

    class Mutation
    private constructor(
        override val request: PreparedOperationRequest,
        val kind: HostedMutationOperation,
        val identity: HostedPlanIdentity,
    ) : Change {
        companion object {
            fun admit(
                request: PreparedOperationRequest,
                kind: HostedMutationOperation,
                identity: HostedPlanIdentity,
            ): Refinement<Mutation, HostFailure> {
                if (request.operation != kind.canonical) return Refinement.Rejected(HostFailure.OPERATION_UNSUPPORTED)
                val matches =
                    when (val effect = request.hostedEffect) {
                        is HostedRequestEffect.ChangeApply ->
                            kind == HostedMutationOperation.CHANGE_APPLY && effect.planIdentity.value == identity.value
                        is HostedRequestEffect.ChangeRecover ->
                            kind == HostedMutationOperation.CHANGE_RECOVER &&
                                effect.planIdentity.value == identity.value
                        HostedRequestEffect.ChangeRestore,
                        HostedRequestEffect.ChangeCleanup,
                        is HostedRequestEffect.ChangePlan,
                        is HostedRequestEffect.QueryRun,
                        is HostedRequestEffect.Operation -> false
                    }
                return if (matches) Refinement.Refined(Mutation(request, kind, identity))
                else Refinement.Rejected(HostFailure.INVALID_REQUEST)
            }
        }
    }

    class Read
    private constructor(
        val request: PreparedOperationRequest,
        val kind: HostReadOperation,
    ) : ModelReader {
        companion object {
            fun admit(request: PreparedOperationRequest): Refinement<Read, HostFailure> =
                when (val kind = HostReadOperation.admit(request.operation)) {
                    is Refinement.Refined -> Refinement.Refined(Read(request, kind.value))
                    is Refinement.Rejected -> kind
                }
        }
    }
}

/** One transmission of an operation to the Host. */
sealed interface HostAttempt {
    val operation: HostOperation

    /** The Host needs an imported model with each change that it knows. */
    data class First(override val operation: HostOperation) : HostAttempt

    /** The files moved while the Host evaluated the first attempt. */
    data class AfterMove(override val operation: HostOperation.ModelReader) : HostAttempt

    /** The Host answered an earlier attempt with [needs], and a preparation came in between. */
    data class AfterImport(
        override val operation: HostOperation.ModelReader,
        val needs: ModelInputRevision,
        val preparation: Preparation,
    ) : HostAttempt

    /** The first preparation can share an import that began before the change. The second one begins after it. */
    enum class Preparation {
        MAY_SHARE_AN_IMPORT,
        BEGAN_AFTER_THE_CHANGE,
    }
}

/** Exactly the semantic reads supported by the existing-project host. */
@kotlinx.serialization.Serializable
enum class HostReadOperation(val canonical: CanonicalOperation) {
    QUERY_RUN(CanonicalOperation.QUERY_RUN),
    SOURCE_READ(CanonicalOperation.SOURCE_READ),
    DIAGNOSTIC_CHECK(CanonicalOperation.DIAGNOSTIC_CHECK),
    DECLARED_EFFECTS_CHECK(CanonicalOperation.DECLARED_EFFECTS_CHECK),
    CALL_REPLACEMENT_PLAN(CanonicalOperation.CALL_REPLACEMENT_PLAN),
    INSPECTION_RUN(CanonicalOperation.INSPECTION_RUN);

    companion object {
        fun admit(operation: CanonicalOperation): Refinement<HostReadOperation, HostFailure> =
            entries.singleOrNull { it.canonical == operation }?.let { Refinement.Refined(it) }
                ?: Refinement.Rejected(HostFailure.OPERATION_UNSUPPORTED)
    }
}

/** The only runtime capability this path receives; it cannot demand an isolated worker. */
fun interface HostClient {
    fun query(root: CanonicalRoot, operation: HostOperation): HostExchange
}

sealed interface HostExchange {
    class Received(val document: CanonicalJsonDocument) : HostExchange

    class Semantic(val outcome: ProjectedOperationOutcome) : HostExchange

    class HostRejected(
        val document: CanonicalJsonDocument,
        val recovery: HostedPresemanticRecovery = HostedPresemanticRecovery.None,
    ) : HostExchange

    data class Rejected(val failure: HostFailure) : HostExchange
}

/** Schema-admitted host failure that proves no semantic operation was evaluated. */
sealed interface HostedPresemanticRecovery {
    data object None : HostedPresemanticRecovery

    /** The operation can be sent again after an import that contains the change [needs]. */
    data class ModelReload(val needs: ModelInputRevision) : HostedPresemanticRecovery
}

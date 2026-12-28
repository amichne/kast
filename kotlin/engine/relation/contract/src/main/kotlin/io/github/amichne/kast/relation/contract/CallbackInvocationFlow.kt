package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.SemanticReadIdentity
import java.util.Collections

enum class CallbackInvocationFlowCause {
    FINALLY_UNSUPPORTED,
    ABRUPT_COMPLETION,
    STORED_CALLBACK,
    RETURNED_CALLBACK,
    UNSUPPORTED_CALLBACK_SUPPLY,
    ANONYMOUS_IDENTITY_UNAVAILABLE,
    UNRESOLVED_ARGUMENT_MAPPING,
    SUPPLIER_TARGET_MISMATCH,
    SUPPLIER_INVOCATION_UNAVAILABLE,
    SUPPLIER_INVOCATION_MISMATCH,
    SUPPLIER_BINDING_REJECTED,
    SUPPLIER_ARGUMENT_UNAVAILABLE,
    UNRESOLVED_PARAMETER_REFERENCE,
    EXTERNAL_CALLABLE,
    OUTSIDE_DOMAIN,
    DEPENDENCY_CONTRACT_EFFECT_UNPROVEN,
    DEPENDENCY_DEFERRED_MODEL_UNPROVEN,
    DEPENDENCY_BINARY_UNAVAILABLE,
    DEPENDENCY_BINARY_CHANGED,
    DEPENDENCY_TARGET_UNAVAILABLE,
    PARAMETER_ESCAPES,
    CALLBACK_CYCLE,
    NESTED_CALLBACK_EXECUTION,
    NO_INVOCATION_PROVEN,

    /** The lambda goes to a member with no body, such as an interface or abstract member. No read code runs it. */
    UNIMPLEMENTED_CALLEE,

    /** The lambda goes to an open or interface member. An override that the scan does not read can run or store it. */
    OVERRIDABLE_CALLEE,
    WORK_LIMIT_REACHED,
    TIME_LIMIT_REACHED,
    RESULT_LIMIT_REACHED,
    BYTE_LIMIT_REACHED,

    /** Compiler evidence for the callable contradicts the declared effect the query applied to it. */
    DECLARED_EFFECT_CONTRADICTED,
}

sealed interface CallbackBindingEvidence {
    data class Bound(val binding: CallbackArgumentBinding) : CallbackBindingEvidence

    data class Default(val binding: CallbackDefaultBinding) : CallbackBindingEvidence

    data class Direct(val binding: CallbackDirectInvocationBinding) : CallbackBindingEvidence

    data class DependencyContract(val binding: CallbackDependencyContract) : CallbackBindingEvidence

    data class DeferredDependency(val binding: CallbackDeferredDependency) : CallbackBindingEvidence

    /** A declared effect names the member that later runs the stored callback. */
    data class DeclaredInvoker(val binding: CallbackDeclaredInvoker) : CallbackBindingEvidence

    data class Unavailable(val cause: CallbackInvocationFlowCause) : CallbackBindingEvidence
}

/** Possible static invocation evidence; neither mapping nor containment establishes runtime execution. */
@ConsistentCopyVisibility
data class CallbackInvocationFlow
private constructor(
    val basis: SemanticReadIdentity,
    val body: RelationCallableBody.Anonymous,
    val binding: CallbackBindingEvidence,
    val invocations: List<CallbackParameterInvocation>,
    val obligations: Set<CallbackInvocationFlowCause>,
    val ownerBindings: List<CallbackBodyBinding> = emptyList(),
    val scan: CallbackInvocationScan = CallbackInvocationScan.INCOMPLETE,
    val forwarding: CallbackForwardingEvidence = CallbackForwardingEvidence.InvocationRoutes,
) {
    /** Read once for each flow, because several routes can share one enclosing flow. */
    internal val runs: CallbackRuns by lazy(LazyThreadSafetyMode.PUBLICATION) { provenRuns() }

    /** Read once for each flow, for the same reason. */
    internal val evidence: CallbackEvidence by lazy(LazyThreadSafetyMode.PUBLICATION) { readEvidence() }

    /** Conservative detached proof storage; wire presentation retains its independent encoded byte guard. */
    val retainedBytes: Long =
        4096L
            .addBytes(canonicalProjection(includeOwnerExecution = false).utf8Size().multiplyBytes(4))
            .let { bytes ->
                ownerBindings.fold(bytes) { total, owner -> total.addBytes(owner.execution.retainedBytes) }
            }
            .addBytes(
                when (binding) {
                    is CallbackBindingEvidence.Bound -> valueSiteStorageBytes(binding.binding.invocation.resultSite())
                    is CallbackBindingEvidence.DeferredDependency,
                    is CallbackBindingEvidence.DependencyContract,
                    is CallbackBindingEvidence.DeclaredInvoker,
                    is CallbackBindingEvidence.Default,
                    is CallbackBindingEvidence.Direct,
                    is CallbackBindingEvidence.Unavailable -> 256L
                }
            )
            .let { bytes ->
                when (forwarding) {
                    CallbackForwardingEvidence.InvocationRoutes -> bytes
                    is CallbackForwardingEvidence.ExhaustedGraph -> bytes.addBytes(forwarding.graph.retainedBytes)
                }
            }

    /** Refines owner facts and discharges nesting only when the shared composer proves every owner route. */
    fun withOwnerBindings(
        additional: List<CallbackBodyBinding>
    ): Refinement<CallbackInvocationFlow, CallbackInvocationFlowFailure> {
        val combined = ownerBindings + additional
        val causes = obligations + combined.flatMap { it.obligations }
        if (
            scan == CallbackInvocationScan.EXHAUSTIVE &&
                CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION !in obligations &&
                !admitsExhaustiveCallbackScan(causes)
        )
            return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_SCAN_PROOF)
        val refined =
            copy(
                obligations = Collections.unmodifiableSet(causes),
                ownerBindings = Collections.unmodifiableList(combined.toList()),
                scan = if (admitsExhaustiveCallbackScan(causes)) scan else CallbackInvocationScan.INCOMPLETE,
            )
        when (val admitted = admitCallbackOwnerBindings(refined, combined)) {
            is Refinement.Rejected -> return admitted
            is Refinement.Refined -> Unit
        }
        return when (val graph = CompleteCallbackFlowGraph.admit(refined)) {
            is Refinement.Refined ->
                Refinement.Refined(
                    refined.copy(
                        obligations =
                            Collections.unmodifiableSet(
                                refined.obligations - CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION
                            )
                    )
                )
            is Refinement.Rejected -> refined.withCompositionFailure(graph.failure)
        }
    }

    private fun withCompositionFailure(
        failure: StaticCallbackGraphFailure
    ): Refinement<CallbackInvocationFlow, CallbackInvocationFlowFailure> =
        when (failure) {
            is StaticCallbackGraphFailure.InvalidFlow -> Refinement.Rejected(failure.cause)
            is StaticCallbackGraphFailure.Unavailable -> withCompositionCause(failure.cause)
            StaticCallbackGraphFailure.CyclicRoute -> withCompositionCause(CallbackInvocationFlowCause.CALLBACK_CYCLE)
            is StaticCallbackGraphFailure.ImmutableUnresolved,
            is StaticCallbackGraphFailure.Unresolved,
            is StaticCallbackGraphFailure.UnprovenPolicy,
            StaticCallbackGraphFailure.IncompleteScan,
            StaticCallbackGraphFailure.UnsupportedDefaultSupply,
            StaticCallbackGraphFailure.MissingNamedOwner,
            StaticCallbackGraphFailure.SupplierIdentityMismatch,
            StaticCallbackGraphFailure.OutsideWorkspace,
            StaticCallbackGraphFailure.NonCallableTarget -> Refinement.Refined(this)
        }

    private fun withCompositionCause(cause: CallbackInvocationFlowCause) =
        Refinement.Refined(
            copy(
                obligations = Collections.unmodifiableSet(obligations + cause),
                scan = CallbackInvocationScan.INCOMPLETE,
            )
        )

    companion object {
        fun fromCompiler(
            basis: SemanticReadIdentity,
            body: RelationCallableBody.Anonymous,
            binding: CallbackBindingEvidence,
            invocations: List<CallbackParameterInvocation>,
            obligations: Set<CallbackInvocationFlowCause>,
            scan: CallbackInvocationScan = CallbackInvocationScan.INCOMPLETE,
            forwarding: CallbackForwardingEvidence = CallbackForwardingEvidence.InvocationRoutes,
        ): Refinement<CallbackInvocationFlow, CallbackInvocationFlowFailure> {
            val admitted = admitCallbackFlowEvidence(basis, body, binding, invocations, obligations)
            when (admitted) {
                is Refinement.Refined -> Unit
                is Refinement.Rejected -> return admitted
            }
            if (scan == CallbackInvocationScan.EXHAUSTIVE && !admitsExhaustiveCallbackScan(obligations))
                return Refinement.Rejected(CallbackInvocationFlowFailure.INVALID_SCAN_PROOF)
            if (invocations.distinct().size != invocations.size)
                return Refinement.Rejected(CallbackInvocationFlowFailure.DUPLICATE_INVOCATION)
            when (val graph = admitCallbackForwardingEvidence(binding, scan, invocations, forwarding, obligations)) {
                is Refinement.Refined -> Unit
                is Refinement.Rejected -> return graph
            }
            when (val scanProof = admitCallbackScan(binding, scan, invocations, obligations)) {
                is Refinement.Refined -> Unit
                is Refinement.Rejected -> return scanProof
            }
            if (
                (callbackExecutionNeedsQualification(binding, invocations) || forwarding.needsQualification()) &&
                    CallbackInvocationFlowCause.NESTED_CALLBACK_EXECUTION !in obligations
            )
                return Refinement.Rejected(CallbackInvocationFlowFailure.MISSING_OBLIGATION)
            return Refinement.Refined(
                CallbackInvocationFlow(
                    basis = basis,
                    body = body,
                    binding = binding,
                    invocations = Collections.unmodifiableList(invocations.toList()),
                    obligations = Collections.unmodifiableSet(obligations.toSet()),
                    scan = scan,
                    forwarding = forwarding,
                )
            )
        }
    }
}

internal fun CallbackForwardingEvidence.needsQualification(): Boolean =
    when (this) {
        CallbackForwardingEvidence.InvocationRoutes -> false
        is CallbackForwardingEvidence.ExhaustedGraph ->
            graph.forwardings.any {
                val owner = it.target.invocationOwner
                owner !is RelationCallableBody.Named || owner.compilerIdentity != it.source.callable.compilerIdentity
            }
    }

enum class CallbackInvocationFlowFailure {
    BASIS_MISMATCH,
    BODY_OUTSIDE_ARGUMENT,
    PARAMETER_OUTSIDE_CALLABLE,
    INVALID_PARAMETER_POSITION,
    INVOCATION_OUTSIDE_CALLABLE,
    INVOCATION_OUTSIDE_OWNER,
    UNBOUND_INVOCATION,
    DUPLICATE_INVOCATION,
    MISSING_OBLIGATION,
    UNSUPPORTED_CALLABLE_TRANSFER,
    INVALID_CALLABLE_TRANSFER_PATH,
    CALLABLE_TRANSFER_BINDING_MISMATCH,
    INVOCATION_OUTSIDE_SUPPLYING_OWNER,
    OWNER_BINDING_MISMATCH,
    DUPLICATE_OWNER_BINDING,
    INVALID_SCAN_PROOF,
    INVALID_FORWARDING_PATH,
    INVALID_DEPENDENCY_CONTRACT,
}

sealed interface CallbackInvocationFlowRead {
    data class Immutable(val flow: ImmutableCallbackInvocationFlow) : CallbackInvocationFlowRead

    data class Observed(val flow: CallbackInvocationFlow) : CallbackInvocationFlowRead

    data class Unavailable(val cause: CallbackInvocationFlowCause) : CallbackInvocationFlowRead

    data class ContractRejected(val cause: CallbackInvocationFlowFailure) : CallbackInvocationFlowRead
}

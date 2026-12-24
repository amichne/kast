package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.EvidenceSources
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryConstraints
import io.github.amichne.kast.symbol.contract.SymbolGeneratedSourcePolicy
import io.github.amichne.kast.symbol.contract.SymbolLibraryPolicy
import io.github.amichne.kast.symbol.contract.SymbolSearchScope
import io.github.amichne.kast.symbol.contract.SymbolSourceKindPolicy
import io.github.amichne.kast.workspace.contract.ImportedSourceRoots

/** The deliberately finite first compiler-supported transfer domain. */
enum class ValueTransferKind {
    LOCAL_BINDING,
    LOCAL_READ,
    ARGUMENT,
    RETURN,
    PROPERTY_ASSIGNMENT,
    BRANCH_ALTERNATIVE,
    WRAPPER_RETURN,
    RECEIVER,
    SOURCE_CALL_ENTRY,
    /** Source return to a call result, including a conditional compiler-declared binary callback result. */
    SOURCE_CALL_RETURN,
    FIELD_READ,
    CONSTRUCTOR_FIELD,
    CAST_RESULT,
    STRING_CONTENT,
    PRIMITIVE_DERIVATION,
}

enum class ValueTransferFailure {
    EVIDENCE_MISMATCH,
    BASIS_MISMATCH,
    ROLE_MISMATCH,
    SELF_EDGE,
}

/** A native-confirmed transfer. Model continuations are a separate evidence type. */
class ValueTransfer
private constructor(
    val source: ValueSite,
    val target: ValueSite,
    val kind: ValueTransferKind,
    val evidence: ValueTransferEvidence,
) {
    internal fun shareCallableEvidence(proofs: ValueFlowSiteSharing): ValueTransfer {
        val sharedSource = proofs.site(source)
        val sharedTarget = proofs.site(target)
        val sharedEvidence = proofs.evidence(evidence)
        return if (sharedSource === source && sharedTarget === target && sharedEvidence === evidence) this
        else ValueTransfer(sharedSource, sharedTarget, kind, sharedEvidence)
    }

    companion object {
        fun declaredCallbackResult(
            source: ValueSite,
            binding: DeclaredCallbackValueBinding,
        ): Refinement<ValueTransfer, ValueFlowUnsupportedCause> = binding.resultTransfer(source)

        /** The native adapter owns semantic confirmation; this constructor preserves its detached invariants. */
        fun fromCompiler(
            source: ValueSite,
            target: ValueSite,
            kind: ValueTransferKind,
            evidence: ValueTransferEvidence = ValueTransferEvidence.Direct,
        ): Refinement<ValueTransfer, ValueTransferFailure> {
            if (source.basis != target.basis) return Refinement.Rejected(ValueTransferFailure.BASIS_MISMATCH)
            if (source.identity == target.identity) return Refinement.Rejected(ValueTransferFailure.SELF_EDGE)
            if (!source.conditions.admits(source, target, kind))
                return Refinement.Rejected(ValueTransferFailure.EVIDENCE_MISMATCH)
            if (!evidence.admits(source, target, kind))
                return Refinement.Rejected(ValueTransferFailure.EVIDENCE_MISMATCH)
            val rolesMatch = kind.admitsRoles(source, target)
            return if (rolesMatch) Refinement.Refined(ValueTransfer(source, target, kind, evidence))
            else Refinement.Rejected(ValueTransferFailure.ROLE_MISMATCH)
        }
    }

    override fun equals(other: Any?): Boolean =
        other is ValueTransfer &&
            source == other.source &&
            target == other.target &&
            kind == other.kind &&
            evidence == other.evidence

    override fun hashCode(): Int =
        31 * (31 * (31 * source.hashCode() + target.hashCode()) + kind.hashCode()) + evidence.hashCode()
}

enum class ValueFlowUnsupportedCause {
    FINALLY_UNSUPPORTED,
    ABRUPT_COMPLETION,
    EXTERNAL_CALL,
    UNMODELED_CALL,
    MUTABLE_CONTROL_FLOW,
    UNSUPPORTED_EXPRESSION,
    UNRESOLVED_REFERENCE,
    UNSUPPORTED_PROPERTY,
    UNSUPPORTED_RETURN,
    NESTED_EXECUTION,
    OUTSIDE_DOMAIN,
    RESULT_LIMIT_REACHED,
    WORK_LIMIT_REACHED,
    TIME_LIMIT_REACHED,
    BYTE_LIMIT_REACHED,
    ACCESS_PATH_DEPTH_EXCEEDED,
    CALL_CONTEXT_DEPTH_EXCEEDED,
    RECURSIVE_SOURCE_CALL,

    /** K2 resolved the step to a Java source member, and the selected flow follows Kotlin only. */
    JAVA_BOUNDARY,

    /** K2 resolved the call, but a subclass can override the selected body and no proof selects the one that runs. */
    UNPROVEN_DISPATCH,
}

/** Where a read stops: at a source expression that it cannot follow, or at a grant that ends the read itself. */
enum class ValueFlowStopLocation {
    /** The read examined an expression and has no fact that follows the value through it. */
    EXPRESSION,

    /** A work, result, time or byte grant ended the read. No expression is the cause. */
    GRANT,
}

/** A stop at an expression names that expression's kind and range; a grant stop names none. */
val ValueFlowUnsupportedCause.stopLocation: ValueFlowStopLocation
    get() =
        when (this) {
            ValueFlowUnsupportedCause.RESULT_LIMIT_REACHED,
            ValueFlowUnsupportedCause.WORK_LIMIT_REACHED,
            ValueFlowUnsupportedCause.TIME_LIMIT_REACHED,
            ValueFlowUnsupportedCause.BYTE_LIMIT_REACHED -> ValueFlowStopLocation.GRANT
            ValueFlowUnsupportedCause.FINALLY_UNSUPPORTED,
            ValueFlowUnsupportedCause.ABRUPT_COMPLETION,
            ValueFlowUnsupportedCause.EXTERNAL_CALL,
            ValueFlowUnsupportedCause.UNMODELED_CALL,
            ValueFlowUnsupportedCause.MUTABLE_CONTROL_FLOW,
            ValueFlowUnsupportedCause.UNSUPPORTED_EXPRESSION,
            ValueFlowUnsupportedCause.UNRESOLVED_REFERENCE,
            ValueFlowUnsupportedCause.UNSUPPORTED_PROPERTY,
            ValueFlowUnsupportedCause.UNSUPPORTED_RETURN,
            ValueFlowUnsupportedCause.NESTED_EXECUTION,
            ValueFlowUnsupportedCause.OUTSIDE_DOMAIN,
            ValueFlowUnsupportedCause.ACCESS_PATH_DEPTH_EXCEEDED,
            ValueFlowUnsupportedCause.CALL_CONTEXT_DEPTH_EXCEEDED,
            ValueFlowUnsupportedCause.RECURSIVE_SOURCE_CALL,
            ValueFlowUnsupportedCause.JAVA_BOUNDARY,
            ValueFlowUnsupportedCause.UNPROVEN_DISPATCH -> ValueFlowStopLocation.EXPRESSION
        }

enum class ValueFlowTerminal {
    SupportedDomainExhausted,
    Unresolved,
    ResourceSuspended,
}

enum class ValueFlowStepFailure {
    INVALID_PROGRESS,
    WORK_LIMIT_EXCEEDED,
    RESULT_LIMIT_EXCEEDED,
    DETACHED_CAPACITY_EXCEEDED,
    DOMAIN_MISMATCH,
    SOURCE_MISMATCH,
    BASIS_MISMATCH,
    UNRESOLVED_OBLIGATIONS,
    MISSING_OBLIGATION,
}

sealed interface ValueFlowRejection {
    data object STALE_SITE : ValueFlowRejection

    data object OUTSIDE_DOMAIN : ValueFlowRejection

    data object OWNER_UNAVAILABLE : ValueFlowRejection

    data object AUTHORITY_MOVED : ValueFlowRejection

    data object UNSUPPORTED_SEED : ValueFlowRejection

    data object UNRESOLVED_SEED : ValueFlowRejection

    data object GRANT_TOO_SMALL : ValueFlowRejection

    data object NESTED_EXECUTION : ValueFlowRejection

    /** Operational evidence belongs to this rejection, never to an incidental run-scoped log entry. */
    sealed interface Native : ValueFlowRejection {
        data class HostUnavailable(val operation: ValueNativeOperation, val prerequisite: ValueNativePrerequisite) :
            Native

        data class Unexpected(val operation: ValueNativeOperation, val failure: ValueNativeUnexpectedFailure) : Native

        data class RelationRejected(val origin: ValueNativeRelationOrigin, val rejection: RelationCompilerRejection) :
            Native

        data class PortUnconfigured(val operation: ValueNativeOperation) : Native
    }
}

sealed interface ValueFlowRead {
    data class Observed(val step: ValueFlowStep) : ValueFlowRead

    data class Suspended(
        val step: ValueFlowStep,
        val remainder: LocalBindingReadRemainder,
        val cause: ValueFlowSuspensionCause,
    ) : ValueFlowRead

    data class Rejected(val cause: ValueFlowRejection, val examinedWorkUnits: RelationWorkCount) : ValueFlowRead

    /** A failed detached invariant retains its exact finite cause instead of becoming native unavailability. */
    data class ContractRejected(val cause: ValueFlowStepFailure, val examinedWorkUnits: RelationWorkCount) :
        ValueFlowRead
}

/**
 * One-hop compiler work; existing query tasks own scheduling, grants, retention and continuations.
 *
 * Each operation is abstract, so no implementation can drop placement by accident. A port that has no Host documents
 * states that with [withoutPlacement]. No port answers coverage: the caller asks the coverage check, and a read needs
 * the proof.
 */
interface ValueFlowCompilerPort {
    /** [imported] is the caller's proof that the request's [evidenceSources] were imported. */
    suspend fun read(request: ValueFlowRequest, imported: ImportedSourceRoots): ValueFlowRead

    /** Reads the line and column of each requested range from the Host document under the same read authority. */
    suspend fun place(request: ValueSitePlacementRequest): ValueSitePlacementRead

    companion object {
        /**
         * A port that reads value flow with [flow] and places no site: each placement is
         * [ValueSitePlacementFailure.PORT_UNCONFIGURED].
         */
        fun withoutPlacement(flow: suspend (ValueFlowRequest) -> ValueFlowRead): ValueFlowCompilerPort =
            object : ValueFlowCompilerPort {
                override suspend fun read(request: ValueFlowRequest, imported: ImportedSourceRoots): ValueFlowRead =
                    flow(request)

                override suspend fun place(request: ValueSitePlacementRequest): ValueSitePlacementRead =
                    ValueSitePlacementRead.Unplaced(ValueSitePlacementFailure.PORT_UNCONFIGURED, RelationWorkCount.NONE)
            }
    }
}

/** Each version fixes which native transfers a query can use. */
enum class ValueFlowSemantics {
    KOTLIN_FORWARD_V1,
    KOTLIN_JAVA_FORWARD_V2,
}

/** Carries the native grant and semantic expansion domain together with the exact input value. */
data class ValueFlowRequest(
    val source: ValueSite,
    val budget: RelationBudget,
    val boundary: RelationSearchBoundary,
    val remainder: LocalBindingReadRemainder? = null,
    val semantics: ValueFlowSemantics = ValueFlowSemantics.KOTLIN_FORWARD_V1,
)

/**
 * A value flow follows a value from one site through the boundary's expansion domain. The domain selects the paths. A
 * declaration outside it can decide a step inside it, such as the callable that an argument site resolves to, so the
 * completeness of a flow rests on every source of the workspace.
 */
fun ValueFlowRequest.evidenceSources(): EvidenceSources =
    EvidenceSources(
        SymbolSearchScope.Workspace(
            SymbolSourceKindPolicy.PRODUCTION_AND_TEST,
            SymbolGeneratedSourcePolicy.INCLUDE,
            SymbolLibraryPolicy.EXCLUDE,
        ),
        SymbolDiscoveryConstraints.None,
    )

private fun ValueTransferKind.admitsRoles(source: ValueSite, target: ValueSite): Boolean =
    when (this) {
        ValueTransferKind.LOCAL_BINDING -> target.role == ValueRole.LocalBinding
        ValueTransferKind.LOCAL_READ ->
            (source.role == ValueRole.LocalBinding || source.role is ValueRole.Formal) &&
                target.role == ValueRole.LocalRead
        ValueTransferKind.ARGUMENT -> target.role is ValueRole.Argument
        ValueTransferKind.RECEIVER -> target.role is ValueRole.Receiver
        ValueTransferKind.RETURN -> target.role == ValueRole.Return
        ValueTransferKind.PROPERTY_ASSIGNMENT -> target.role == ValueRole.PropertyAssignment
        ValueTransferKind.BRANCH_ALTERNATIVE -> target.role == ValueRole.ExpressionResult
        ValueTransferKind.STRING_CONTENT -> target.role == ValueRole.ExpressionResult
        ValueTransferKind.PRIMITIVE_DERIVATION,
        ValueTransferKind.CAST_RESULT ->
            (source.role == ValueRole.ExpressionResult || source.role == ValueRole.LocalRead) &&
                target.role == ValueRole.ExpressionResult
        ValueTransferKind.WRAPPER_RETURN ->
            source.role is ValueRole.Argument &&
                target.enclosing.valueIdentity == source.role.call.enclosing.valueIdentity &&
                target.range == source.role.call.range &&
                target.role == ValueRole.ExpressionResult &&
                target.executionOwner == source.role.call.executionOwner
        ValueTransferKind.SOURCE_CALL_ENTRY -> target.role is ValueRole.Formal
        ValueTransferKind.SOURCE_CALL_RETURN ->
            target.role == ValueRole.ExpressionResult ||
                target.role is ValueRole.LoopResult ||
                target.role is ValueRole.StringConversionResult
        ValueTransferKind.FIELD_READ,
        ValueTransferKind.CONSTRUCTOR_FIELD -> target.role == ValueRole.ExpressionResult
    }

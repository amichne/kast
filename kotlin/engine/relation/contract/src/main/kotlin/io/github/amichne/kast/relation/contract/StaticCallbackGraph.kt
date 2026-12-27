package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.CanonicalCompilerCallableSignature
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence

/** Graph nodes retain compiler identities and exact supplier context; formals from different calls never merge. */
sealed interface StaticCallbackNode {
    sealed interface Callable : StaticCallbackNode

    data class Named internal constructor(val callable: RelationCallableBody.Named) : Callable

    data class Anonymous internal constructor(val body: RelationCallableBody.Anonymous) : Callable

    data class DeferredSupplier internal constructor(val owner: CallbackDeferredSupplier) : StaticCallbackNode

    @ConsistentCopyVisibility
    data class ClassReference private constructor(val declaration: CompilerGroundedSymbolEvidence) :
        StaticCallbackNode {
        companion object {
            internal fun fromCompiler(
                declaration: CompilerGroundedSymbolEvidence
            ): Refinement<ClassReference, StaticCallbackGraphFailure> =
                when (declaration.signature) {
                    is CanonicalCompilerSignature.ClassLike,
                    is CanonicalCompilerSignature.LocalClass -> Refinement.Refined(ClassReference(declaration))
                    is CanonicalCompilerCallableSignature,
                    is CanonicalCompilerSignature.Property,
                    is CanonicalCompilerSignature.LocalProperty,
                    is CanonicalCompilerSignature.TypeAlias,
                    is CanonicalCompilerSignature.EnumEntry,
                    is CanonicalCompilerSignature.AnonymousObject ->
                        Refinement.Rejected(StaticCallbackGraphFailure.NonCallableTarget)
                }
        }
    }

    data class Formal
    internal constructor(
        val parameter: CallbackParameterIdentity,
        val supply: CallbackArgumentBinding,
    ) : StaticCallbackNode
}

/** Static value/invocation relationships. None of these edges asserts runtime activation. */
sealed interface StaticCallbackEdge {
    val source: StaticCallbackNode
    val target: StaticCallbackNode

    data class ImmutableUses
    internal constructor(
        override val source: StaticCallbackNode.Callable,
        override val target: StaticCallbackNode.Anonymous,
        val evidence: ImmutableCallbackInvocationFlow,
        val use: ImmutableCallbackInvocationUse,
    ) : StaticCallbackEdge

    data class Supply
    internal constructor(
        override val source: StaticCallbackNode.Callable,
        override val target: StaticCallbackNode.Formal,
        val body: StaticCallbackNode.Anonymous,
        val binding: CallbackArgumentBinding,
    ) : StaticCallbackEdge

    data class Forward
    internal constructor(
        override val source: StaticCallbackNode.Formal,
        override val target: StaticCallbackNode.Formal,
        val evidence: CallbackParameterForwarding,
    ) : StaticCallbackEdge

    data class Invoke
    internal constructor(
        override val source: StaticCallbackNode.Formal,
        override val target: StaticCallbackNode.Anonymous,
        val owner: StaticCallbackNode.Callable,
        val evidence: CallbackParameterInvocation,
    ) : StaticCallbackEdge

    data class DirectInvoke
    internal constructor(
        override val source: StaticCallbackNode.Callable,
        override val target: StaticCallbackNode.Anonymous,
        val evidence: CallbackDirectInvocationBinding,
    ) : StaticCallbackEdge

    data class NestedDirectInvoke
    internal constructor(
        override val source: StaticCallbackNode.Anonymous,
        override val target: StaticCallbackNode.Anonymous,
        val evidence: CallbackDirectInvocationBinding,
    ) : StaticCallbackEdge

    data class DependencyContractInvoke
    internal constructor(
        override val source: StaticCallbackNode.Callable,
        override val target: StaticCallbackNode.Anonymous,
        val evidence: CallbackDependencyContract,
    ) : StaticCallbackEdge

    /** The lexical owner supplies the body; [evidence] names the member a declared effect says runs it later. */
    data class DeclaredInvokerSupply
    internal constructor(
        override val source: StaticCallbackNode.Named,
        override val target: StaticCallbackNode.Anonymous,
        val evidence: CallbackDeclaredInvoker,
    ) : StaticCallbackEdge

    data class DependencyDeferredSupply
    internal constructor(
        override val source: StaticCallbackNode.DeferredSupplier,
        override val target: StaticCallbackNode.Anonymous,
        val evidence: CallbackDeferredDependency,
    ) : StaticCallbackEdge

    data class BodyTarget
    internal constructor(
        override val source: StaticCallbackNode.Anonymous,
        override val target: StaticCallbackNode.Named,
        val occurrence: RelationOccurrence,
        val namedCallPolicy: CallbackNamedCallPolicy,
    ) : StaticCallbackEdge

    data class BodyClassReference
    internal constructor(
        override val source: StaticCallbackNode.Anonymous,
        override val target: StaticCallbackNode.ClassReference,
        val occurrence: RelationOccurrence,
        val namedCallPolicy: CallbackNamedCallPolicy,
    ) : StaticCallbackEdge
}

sealed interface StaticCallbackGraphFailure {
    data class Unavailable(val cause: CallbackInvocationFlowCause) : StaticCallbackGraphFailure

    data class InvalidFlow(val cause: CallbackInvocationFlowFailure) : StaticCallbackGraphFailure

    data class ImmutableUnresolved(val flow: ImmutableCallbackInvocationFlow) : StaticCallbackGraphFailure

    data class Unresolved(val flow: CallbackInvocationFlow) : StaticCallbackGraphFailure

    data class UnprovenPolicy(val policy: CallbackNamedCallPolicy) : StaticCallbackGraphFailure

    data object CyclicRoute : StaticCallbackGraphFailure

    data object IncompleteScan : StaticCallbackGraphFailure

    data object UnsupportedDefaultSupply : StaticCallbackGraphFailure

    data object MissingNamedOwner : StaticCallbackGraphFailure

    data object SupplierIdentityMismatch : StaticCallbackGraphFailure

    data object OutsideWorkspace : StaticCallbackGraphFailure

    data object NonCallableTarget : StaticCallbackGraphFailure
}

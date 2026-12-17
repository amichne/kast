package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ProtocolOffset
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryCallbackBindingDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackDependencyContractAuthorityDocument
import io.github.amichne.kast.relation.contract.CallbackArgumentBinding
import io.github.amichne.kast.relation.contract.CallbackBindingEvidence
import io.github.amichne.kast.relation.contract.CallbackDeclaredInvoker
import io.github.amichne.kast.relation.contract.CallbackDependencyContract
import io.github.amichne.kast.relation.contract.CallbackDependencyContractAuthority
import io.github.amichne.kast.relation.contract.CallbackDirectInvocationBinding
import io.github.amichne.kast.relation.contract.RelationOccurrence
import io.github.amichne.kast.relation.contract.ValueCallTarget

/** How the compiler bound a callback's owner: by argument, default, direct call, contract, or deferred supplier. */
internal fun CallbackProjection.binding(value: CallbackBindingEvidence): QueryCallbackBindingDocument? {
    return when (value) {
        is CallbackBindingEvidence.Unavailable ->
            QueryCallbackBindingDocument.Unavailable(value.cause.protocolCallbackDocument())
        is CallbackBindingEvidence.Bound -> bound(value.binding)
        is CallbackBindingEvidence.Default ->
            QueryCallbackBindingDocument.Default(
                parameter(value.binding.parameter) ?: return null,
                occurrence(value.binding.defaultValue) ?: return null,
            )
        is CallbackBindingEvidence.DeferredDependency -> deferredDependency(value.binding)
        is CallbackBindingEvidence.DependencyContract -> dependencyContract(value.binding)
        is CallbackBindingEvidence.DeclaredInvoker -> declaredInvoker(value.binding)
        is CallbackBindingEvidence.Direct -> direct(value.binding)
    }
}

internal fun CallbackProjection.direct(value: CallbackDirectInvocationBinding): QueryCallbackBindingDocument.Direct? =
    QueryCallbackBindingDocument.Direct(
        value.basis.impactDocument().callbackValue() ?: return null,
        occurrence(value.occurrence) ?: return null,
        body(value.owner) ?: return null,
    )

private fun contractAuthority(
    value: CallbackDependencyContractAuthority
): QueryCallbackDependencyContractAuthorityDocument? =
    when (value) {
        is CallbackDependencyContractAuthority.Binary ->
            QueryCallbackDependencyContractAuthorityDocument.Binary(
                ProtocolText.parse(value.classDigest.value).callbackValue() ?: return null,
                value.provenance.protocolCallbackDocument(),
            )
        is CallbackDependencyContractAuthority.DeclaredByEffectSet ->
            QueryCallbackDependencyContractAuthorityDocument.DeclaredByEffectSet(
                value.rule.protocolRuleReference() ?: return null
            )
    }

internal fun CallbackProjection.dependencyContract(
    value: CallbackDependencyContract
): QueryCallbackBindingDocument.DependencyContract? =
    QueryCallbackBindingDocument.DependencyContract(
        value.basis.impactDocument().callbackValue() ?: return null,
        occurrence(value.occurrence) ?: return null,
        body(value.owner) ?: return null,
        dependencyTarget(value.target) ?: return null,
        ProtocolOffset.parse(value.position.value).callbackValue() ?: return null,
        contractAuthority(value.authority) ?: return null,
        value.invocationKind.protocolCallbackDocument(),
    )

internal fun CallbackProjection.declaredInvoker(
    value: CallbackDeclaredInvoker
): QueryCallbackBindingDocument.DeclaredInvoker? =
    QueryCallbackBindingDocument.DeclaredInvoker(
        value.basis.impactDocument().callbackValue() ?: return null,
        occurrence(value.occurrence) ?: return null,
        callable(value.owner.evidence) ?: return null,
        dependencyTarget(value.target) ?: return null,
        ProtocolOffset.parse(value.position.value).callbackValue() ?: return null,
        value.rule.protocolRuleReference() ?: return null,
        dependencyTarget(value.invoker) ?: return null,
    )

internal fun CallbackProjection.bound(value: CallbackArgumentBinding): QueryCallbackBindingDocument.Bound? {
    if (value.frame.target != ValueCallTarget.Direct) return null
    return QueryCallbackBindingDocument.Bound(
        value.invocation.impactDocument().callbackValue() ?: return null,
        occurrence(
            RelationOccurrence.fromBoundary(
                    value.invocation.enclosing.file,
                    value.invocation.range.startInclusive,
                    value.invocation.range.endExclusive,
                )
                .callbackValue() ?: return null
        ) ?: return null,
        body(value.invocationOwner) ?: return null,
        callable(value.invocation.callable) ?: return null,
        ProtocolOffset.parse(value.position.value).callbackValue() ?: return null,
        occurrence(value.parameter) ?: return null,
    )
}

private fun <V, F> Refinement<V, F>.callbackValue(): V? =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> null
    }

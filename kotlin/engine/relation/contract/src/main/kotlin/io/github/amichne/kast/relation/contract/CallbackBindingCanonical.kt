package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalWriter
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence

internal fun CanonicalWriter.binding(evidence: CallbackBindingEvidence) {
    when (evidence) {
        is CallbackBindingEvidence.Bound -> {
            field("BOUND")
            endpoint(evidence.binding.invocation.enclosing)
            range(evidence.binding.invocation.range)
            body(evidence.binding.invocationOwner)
            endpoint(evidence.binding.invocation.callable)
            callFrame(evidence.binding.frame)
            field(evidence.binding.position.value.toString())
            occurrence(evidence.binding.parameter)
        }
        is CallbackBindingEvidence.Default -> {
            field("DEFAULT")
            endpoint(evidence.binding.parameter.callable)
            field(evidence.binding.parameter.position.value.toString())
            occurrence(evidence.binding.parameter.parameter)
            occurrence(evidence.binding.defaultValue)
        }
        is CallbackBindingEvidence.Direct -> {
            field("DIRECT")
            field(evidence.binding.basis.workspaceRoot.value)
            field(evidence.binding.basis.revisionKey)
            occurrence(evidence.binding.occurrence)
            body(evidence.binding.owner)
        }
        is CallbackBindingEvidence.DeferredDependency -> deferredBinding(evidence.binding)
        is CallbackBindingEvidence.DependencyContract -> {
            field("DEPENDENCY_CONTRACT")
            field(evidence.binding.basis.workspaceRoot.value)
            field(evidence.binding.basis.revisionKey)
            occurrence(evidence.binding.occurrence)
            body(evidence.binding.owner)
            field(evidence.binding.target.file.stableValue)
            range(evidence.binding.target.range)
            field(evidence.binding.target.name.value)
            field(evidence.binding.target.signature.canonicalEncoding().value)
            field(evidence.binding.position.value.toString())
            contractAuthority(evidence.binding.authority)
            field(evidence.binding.invocationKind.name)
        }
        is CallbackBindingEvidence.DeclaredInvoker -> declaredInvokerBinding(evidence.binding)
        is CallbackBindingEvidence.Unavailable -> {
            field("UNAVAILABLE")
            field(evidence.cause.name)
        }
    }
}

private fun CanonicalWriter.declaredInvokerBinding(binding: CallbackDeclaredInvoker) {
    field("DECLARED_INVOKER")
    field(binding.basis.workspaceRoot.value)
    field(binding.basis.revisionKey)
    occurrence(binding.occurrence)
    body(binding.owner)
    groundedSymbol(binding.target)
    field(binding.position.value.toString())
    field(binding.rule.pack.value)
    field(binding.rule.version.value.toString())
    field(binding.rule.digest.value)
    field(binding.rule.rule.value)
    groundedSymbol(binding.invoker)
}

private fun CanonicalWriter.groundedSymbol(symbol: CompilerGroundedSymbolEvidence) {
    field(symbol.file.stableValue)
    range(symbol.range)
    field(symbol.name.value)
    field(symbol.compilerIdentity.value)
    field(symbol.signature.canonicalEncoding().value)
}

private fun CanonicalWriter.deferredBinding(binding: CallbackDeferredDependency) {
    field("DEFERRED_DEPENDENCY")
    field(binding.basis.workspaceRoot.value)
    field(binding.basis.revisionKey)
    occurrence(binding.occurrence)
    field(binding.owner.file.stableValue)
    range(binding.owner.range)
    field(binding.owner.evidence.compilerIdentity.value)
    field(binding.owner.evidence.signature.canonicalEncoding().value)
    deferredExecution(binding.owner.execution)
    field(binding.target.file.stableValue)
    range(binding.target.range)
    field(binding.target.name.value)
    field(binding.target.signature.canonicalEncoding().value)
    field(binding.position.value.toString())
    with(binding.binary.classes) {
        field(facade.value)
        field(factory.value)
        field(synchronized.value)
        field(publication.value)
        field(unsafe.value)
        field(modeDispatch.value)
    }
}

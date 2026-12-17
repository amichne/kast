package io.github.amichne.kast.relation.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.evidence.read.CanonicalWriter
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.workspace.contract.SemanticReadRevisionKey

fun CallbackInvocationFlowRead.canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
    when (this@canonicalProjection) {
        is CallbackInvocationFlowRead.Immutable -> append("IMMUTABLE:").append(flow.canonicalProjection())
        is CallbackInvocationFlowRead.Unavailable -> append("UNAVAILABLE:${cause.name}")
        is CallbackInvocationFlowRead.ContractRejected -> append("CONTRACT_REJECTED:${cause.name}")
        is CallbackInvocationFlowRead.Observed -> append("OBSERVED:").append(flow.canonicalProjection())
    }
}

internal fun CallbackInvocationFlow.canonicalProjection(includeOwnerExecution: Boolean = true): CanonicalMaterial =
    CanonicalMaterial.build {
        field(basis.workspaceRoot.value)
        field(basis.revisionKey)
        body(body)
        binding(binding)
        field(scan.name)
        when (val proof = forwarding) {
            CallbackForwardingEvidence.InvocationRoutes -> field("INVOCATION_ROUTES")
            is CallbackForwardingEvidence.ExhaustedGraph -> {
                field("EXHAUSTED_GRAPH")
                formal(proof.graph.root)
                field(proof.graph.formals.size.toString())
                proof.graph.formals.forEach { formal(it) }
                field(proof.graph.forwardings.size.toString())
                proof.graph.forwardings.forEach { forwarding(it) }
            }
        }
        field(invocations.size.toString())
        invocations.forEach { invocation(it) }
        field(ownerBindings.size.toString())
        ownerBindings.forEach { ownerBinding(it, includeOwnerExecution) }
        obligations(obligations)
    }

internal fun CallbackBodyBinding.canonicalProjection(includeOwnerExecution: Boolean = true): CanonicalMaterial =
    CanonicalMaterial.build {
        ownerBinding(this@canonicalProjection, includeOwnerExecution)
    }

internal fun CallbackParameterInvocation.canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
    invocation(this@canonicalProjection)
}

internal fun CallbackParameterIdentity.canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
    formal(this@canonicalProjection)
}

internal fun CallbackParameterForwarding.canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
    forwarding(this@canonicalProjection)
}

private fun CanonicalWriter.invocation(invocation: CallbackParameterInvocation) {
    field(invocation.forwardings.size.toString())
    invocation.forwardings.forEach { forwarding(it) }
    occurrence(invocation.occurrence)
    body(invocation.owner)
    field(invocation.callableTransfers.size.toString())
    invocation.callableTransfers.forEach { transfer ->
        field(transfer.kind.name)
        transferEvidence(transfer.evidence)
        site(transfer.source)
        site(transfer.target)
    }
}

private fun CanonicalWriter.formal(formal: CallbackParameterIdentity) {
    endpoint(formal.callable)
    field(formal.position.value.toString())
    occurrence(formal.parameter)
}

private fun CanonicalWriter.forwarding(forwarding: CallbackParameterForwarding) {
    formal(forwarding.source)
    occurrence(forwarding.argument)
    binding(CallbackBindingEvidence.Bound(forwarding.target))
    field(forwarding.callableTransfers.size.toString())
    forwarding.callableTransfers.forEach { transfer ->
        field(transfer.kind.name)
        transferEvidence(transfer.evidence)
        site(transfer.source)
        site(transfer.target)
    }
}

private fun CanonicalWriter.ownerBinding(owner: CallbackBodyBinding, includeOwnerExecution: Boolean) {
    body(owner.body)
    when (val supply = owner.supply) {
        is CallbackBodySupply.Invocation -> {
            field("INVOCATION")
            occurrence(supply.occurrence)
        }
        is CallbackBodySupply.DefaultParameter -> {
            field("DEFAULT_PARAMETER")
            occurrence(supply.parameter)
        }
        is CallbackBodySupply.DirectInvocation -> {
            field("DIRECT_INVOCATION")
            occurrence(supply.occurrence)
        }
        CallbackBodySupply.Stored -> field("STORED")
        is CallbackBodySupply.Returned -> {
            field("RETURNED")
            occurrence(supply.occurrence)
        }
        CallbackBodySupply.Unsupported -> field("UNSUPPORTED")
    }
    binding(owner.binding)
    obligations(owner.obligations)
    when (val execution = owner.execution) {
        CallbackOwnerExecution.Unproven -> field("UNPROVEN")
        is CallbackOwnerExecution.Observed -> {
            field("OBSERVED")
            if (includeOwnerExecution) field(execution.flow.canonicalProjection())
        }
        is CallbackOwnerExecution.Immutable -> {
            field("IMMUTABLE")
            body(execution.owner)
            if (includeOwnerExecution) field(execution.flow.canonicalProjection())
        }
    }
}

private fun CanonicalWriter.obligations(obligations: Set<CallbackInvocationFlowCause>) {
    field(obligations.size.toString())
    obligations.sortedBy { it.ordinal }.forEach { field(it.name) }
}

internal fun CanonicalWriter.body(body: RelationCallableBody) {
    field(body.file.stableValue)
    range(body.range)
    field(body.compilerIdentity.value)
    when (body) {
        is RelationCallableBody.Named -> {
            field("NAMED")
            field(body.evidence.name.value)
            field(body.evidence.signature.canonicalEncoding().value)
        }
        is RelationCallableBody.Anonymous -> {
            field("ANONYMOUS")
            field(body.signature.canonicalEncoding().value)
        }
    }
}

internal fun CanonicalWriter.endpoint(endpoint: RelationEndpoint) {
    field(endpoint.fingerprint.value)
    field(endpoint.file.stableValue)
    range(endpoint.range)
    field(endpoint.compilerIdentity.value)
    field(endpoint.signature.canonicalEncoding().value)
}

internal fun CanonicalWriter.occurrence(occurrence: RelationOccurrence) {
    field(occurrence.file.stableValue)
    range(occurrence.range)
}

internal fun CanonicalWriter.range(range: ExactDeclarationTextRange) {
    field(range.startInclusive.toString())
    field(range.endExclusive.toString())
}

/** Existing callback field lengths count bytes. The supply inventory uses explicit UTF-16 framing. */
internal fun CanonicalWriter.field(value: String) = utf8Field(value)

internal fun CanonicalWriter.field(value: CanonicalMaterial) = utf8Field(value)

@OptIn(io.github.amichne.kast.evidence.read.EvidenceCodec::class)
internal fun CanonicalWriter.field(value: SemanticReadRevisionKey) = utf8Field(value)

internal fun ImmutableCallbackValue.canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
    when (val value = origin) {
        is ImmutableCallbackValueOrigin.Returned -> factory(value.factory)
        is ImmutableCallbackValueOrigin.Anonymous -> body(value.body)
        is ImmutableCallbackValueOrigin.Named -> {
            field("NAMED_REFERENCE")
            occurrence(value.occurrence)
            endpoint(value.target)
            field(value.receivers.dispatch.canonicalProjection())
            field(value.receivers.extension.canonicalProjection())
        }
    }
    site(source)
    site(destination)
    field(transfers.size.toString())
    transfers.forEach {
        field(it.kind.name)
        transferEvidence(it.evidence)
        site(it.source)
        site(it.target)
    }
}

internal fun ImmutableCallbackInvocationFlow.canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
    field("IMMUTABLE")
    when (val value = origin) {
        is ImmutableCallbackValueOrigin.Returned -> factory(value.factory)
        is ImmutableCallbackValueOrigin.Anonymous -> body(value.body)
        is ImmutableCallbackValueOrigin.Named -> {
            occurrence(value.occurrence)
            endpoint(value.target)
            field(value.receivers.dispatch.canonicalProjection())
            field(value.receivers.extension.canonicalProjection())
        }
    }
    site(source)
    field(scan.name)
    obligations(obligations)
    field(uses.size.toString())
    uses.forEach { immutableUse(it) }
    field(ownerBindings.size.toString())
    ownerBindings.forEach { ownerBinding(it, true) }
}

internal fun CallbackParameterSupplier.canonicalProjection(): CanonicalMaterial = CanonicalMaterial.build {
    binding(CallbackBindingEvidence.Bound(binding))
    when (val selected = selection) {
        is CallbackSupplierSelection.Explicit -> {
            field("EXPLICIT")
            site(selected.argument)
        }
        is CallbackSupplierSelection.Default -> {
            field("DEFAULT")
            binding(CallbackBindingEvidence.Default(selected.declaration))
        }
    }
    field(value.canonicalProjection())
}

private fun CanonicalWriter.factory(value: CallbackFactoryReturn) {
    field("FACTORY_RETURN")
    endpoint(value.invocation.enclosing)
    endpoint(value.invocation.callable)
    field(value.invocation.range.startInclusive.toString())
    field(value.invocation.range.endExclusive.toString())
    field(value.returnedValue.canonicalProjection())
    factoryBody(value.bodyCalls)
    field(value.captures.size.toString())
    value.captures.forEach { capture ->
        binding(CallbackBindingEvidence.Bound(capture.binding))
        when (val selected = capture.selection) {
            is CallbackFactoryCaptureSelection.Explicit -> {
                field("EXPLICIT")
                site(selected.value)
            }
            is CallbackFactoryCaptureSelection.Default -> {
                field("DEFAULT")
                binding(CallbackBindingEvidence.Default(selected.declaration))
            }
        }
        when (val content = capture.content) {
            CallbackFactoryCaptureContent.Scalar -> field("SCALAR")
            is CallbackFactoryCaptureContent.Callable -> {
                field("CALLABLE")
                field(content.values.size.toString())
                content.values.forEach { field(it.canonicalProjection()) }
                field(content.invocations.size.toString())
                content.invocations.forEach { invocation(it) }
            }
        }
    }
}

private fun CanonicalWriter.factoryBody(proof: CallbackFactoryBodyCalls) {
    when (proof) {
        CallbackFactoryBodyCalls.NotApplicable -> field("NOT_APPLICABLE")
        is CallbackFactoryBodyCalls.Exhaustive -> {
            field("EXHAUSTIVE")
            body(proof.body)
            field(proof.calls.size.toString())
            proof.calls.forEach { call ->
                occurrence(call.occurrence)
                when (call) {
                    is CallbackFactoryBodyCall.Named -> {
                        field("NAMED")
                        endpoint(call.target)
                    }
                    is CallbackFactoryBodyCall.Captured -> {
                        field("CAPTURED")
                        formal(call.formal)
                        invocation(call.invocation)
                    }
                    is CallbackFactoryBodyCall.Boundary -> {
                        field("BOUNDARY")
                        field(call.callable.signature.canonicalEncoding().value)
                        field(call.callable.kind.name)
                        field(call.callable.compilerIdentity.value)
                        field(call.callable.origin.name)
                        field(call.callable.moduleKind.name)
                        field(call.callable.moduleName.value)
                        field(call.disposition.name)
                    }
                }
            }
        }
    }
}

private fun CanonicalWriter.immutableUse(use: ImmutableCallbackInvocationUse) {
    field(use.value.canonicalProjection())
    when (use) {
        is ImmutableCallbackInvocationUse.Unused -> field("UNUSED")
        is ImmutableCallbackInvocationUse.Direct -> {
            field("DIRECT")
            binding(CallbackBindingEvidence.Direct(use.binding))
        }
        is ImmutableCallbackInvocationUse.Supplied -> {
            field("SUPPLIED")
            binding(CallbackBindingEvidence.Bound(use.supplier.binding))
            formal(use.summary.formal)
            field(use.summary.invocations.size.toString())
            use.summary.invocations.forEach { invocation(it) }
            field(use.summary.ownerBindings.size.toString())
            use.summary.ownerBindings.forEach { ownerBinding(it, true) }
            obligations(use.summary.obligations)
            field(use.summary.scan.name)
            when (val selection = use.supplier.selection) {
                is CallbackSupplierSelection.Explicit -> {
                    field("EXPLICIT")
                    site(selection.argument)
                }
                is CallbackSupplierSelection.Default -> {
                    field("DEFAULT")
                    occurrence(selection.declaration.defaultValue)
                }
            }
            when (val graph = use.summary.forwarding) {
                CallbackForwardingEvidence.InvocationRoutes -> field("INVOCATION_ROUTES")
                is CallbackForwardingEvidence.ExhaustedGraph -> {
                    field("EXHAUSTED_GRAPH")
                    formal(graph.graph.root)
                    field(graph.graph.formals.size.toString())
                    graph.graph.formals.forEach { formal(it) }
                    field(graph.graph.forwardings.size.toString())
                    graph.graph.forwardings.forEach { forwarding(it) }
                }
            }
        }
    }
}

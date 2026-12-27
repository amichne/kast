package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectRuleDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleUseDocument
import io.github.amichne.kast.query.contract.QueryRelationObservation
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRetainedResult
import io.github.amichne.kast.query.contract.QueryWalkObservation
import io.github.amichne.kast.relation.contract.CallbackBindingEvidence
import io.github.amichne.kast.relation.contract.CallbackBodyBinding
import io.github.amichne.kast.relation.contract.CallbackDependencyContractAuthority
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowCause
import io.github.amichne.kast.relation.contract.CallbackInvocationFlowRead
import io.github.amichne.kast.relation.contract.CallbackOwnerExecution
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffectRuleIdentity
import io.github.amichne.kast.relation.contract.RelationCallbackObservation
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity

/** The set rules that closed a callback flow: each names its rule and the declaration the compiler bound it to. */
internal fun QueryResult.declaredRuleUses(): List<QueryCallbackEffectRuleUseDocument> =
    declaredRuleUses(relationObservations, walkObservations)

internal fun QueryRetainedResult.declaredRuleUses(): List<QueryCallbackEffectRuleUseDocument> =
    declaredRuleUses(relationObservations, walkObservations)

private fun declaredRuleUses(
    relations: List<QueryRelationObservation>,
    walks: List<QueryWalkObservation>,
): List<QueryCallbackEffectRuleUseDocument> =
    (relations.flatMap { it.callbackObservations } +
            walks.flatMap { walk -> walk.callbackObservations.map { it.observation } })
        .flatMap { it.declaredRuleUses() }
        .distinct()

/** The rule that bound the callback, then each rule that bound an owner lambda that runs it, at any depth. */
private fun RelationCallbackObservation.declaredRuleUses(): List<QueryCallbackEffectRuleUseDocument> {
    val flow = (flow as? CallbackInvocationFlowRead.Observed)?.flow ?: return emptyList()
    return listOfNotNull(declaredRuleUse(flow.binding, flow.obligations)) + flow.ownerBindings.ownerRuleUses()
}

/** An owner's execution keeps the owners that run it in turn, so each rule in the chain is a use. */
private fun List<CallbackBodyBinding>.ownerRuleUses(): List<QueryCallbackEffectRuleUseDocument> = flatMap { owner ->
    listOfNotNull(declaredRuleUse(owner.binding, owner.obligations)) +
        when (val execution = owner.execution) {
            CallbackOwnerExecution.Unproven -> emptyList()
            is CallbackOwnerExecution.Observed -> execution.flow.ownerBindings.ownerRuleUses()
            is CallbackOwnerExecution.Immutable -> execution.flow.ownerBindings.ownerRuleUses()
        }
}

private fun declaredRuleUse(
    binding: CallbackBindingEvidence,
    obligations: Set<CallbackInvocationFlowCause>,
): QueryCallbackEffectRuleUseDocument? {
    // A refuted rule stays in the evidence that refuted it; it did not supply the answer, so it is not a use.
    if (CallbackInvocationFlowCause.DECLARED_EFFECT_CONTRADICTED in obligations) return null
    val (identity, target) = binding.declaredRule() ?: return null
    // Dropping a use would erase the set basis of an answer that depends on it, so a rejection is a defect.
    val rule = identity.protocolRuleReference() ?: error("Admitted set rule $identity has no protocol form")
    val declaration = ProtocolText.parse(target.declarationText()).refinedOrDefect()
    val origin =
        when (val file = target.file) {
            is SymbolDiscoveryFileIdentity.Workspace -> QueryAppliedCallbackEffectOriginDocument.Workspace
            is SymbolDiscoveryFileIdentity.External ->
                QueryAppliedCallbackEffectOriginDocument.Library(ProtocolText.parse(file.url.value).refinedOrDefect())
        }
    return QueryCallbackEffectRuleUseDocument(
        rule,
        QueryAppliedCallbackEffectRuleDocument(rule.rule, declaration, origin),
    )
}

/** The set rule a binding applied, with the declaration it bound; compiler and binary bindings applied none. */
private fun CallbackBindingEvidence.declaredRule():
    Pair<DeclaredCallbackEffectRuleIdentity, CompilerGroundedSymbolEvidence>? =
    when (this) {
        is CallbackBindingEvidence.DependencyContract ->
            when (val authority = binding.authority) {
                is CallbackDependencyContractAuthority.DeclaredByEffectSet -> authority.rule to binding.target
                is CallbackDependencyContractAuthority.Binary -> null
            }
        is CallbackBindingEvidence.DeclaredInvoker -> binding.rule to binding.target
        is CallbackBindingEvidence.Bound,
        is CallbackBindingEvidence.Default,
        is CallbackBindingEvidence.Direct,
        is CallbackBindingEvidence.DeferredDependency,
        is CallbackBindingEvidence.Unavailable -> null
    }

/** A rule binds a named function, so its readable form is the qualified name and erased parameter types. */
private fun CompilerGroundedSymbolEvidence.declarationText(): String =
    when (val signature = signature) {
        is CanonicalCompilerSignature.Function ->
            signature.qualifiedIdentity.value + signature.valueParameters.joinToString(",", "(", ")") { it.value }
        is CanonicalCompilerSignature.Property,
        is CanonicalCompilerSignature.TypeAlias,
        is CanonicalCompilerSignature.ClassLike,
        is CanonicalCompilerSignature.EnumEntry,
        is CanonicalCompilerSignature.LocalFunction,
        is CanonicalCompilerSignature.LocalProperty,
        is CanonicalCompilerSignature.LocalClass,
        is CanonicalCompilerSignature.AnonymousObject -> compilerIdentity.value
    }

private fun <Value> io.github.amichne.kast.kernel.Refinement<Value, *>.refinedOrDefect(): Value =
    when (this) {
        is io.github.amichne.kast.kernel.Refinement.Refined -> value
        is io.github.amichne.kast.kernel.Refinement.Rejected ->
            error("Admitted rule evidence has no protocol form: $failure")
    }

package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ProtocolText
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectOriginDocument
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectRuleDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectRuleUseDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEvidenceDocument
import io.github.amichne.kast.protocol.contract.WeakestCallbackEvidenceDocument
import io.github.amichne.kast.query.contract.QueryExecutionResult
import io.github.amichne.kast.query.contract.QueryRelationObservation
import io.github.amichne.kast.query.contract.QueryResult
import io.github.amichne.kast.query.contract.QueryRetainedResult
import io.github.amichne.kast.query.contract.QueryWalkObservation
import io.github.amichne.kast.relation.contract.AppliedCallbackEffectRule
import io.github.amichne.kast.relation.contract.CallbackEvidence
import io.github.amichne.kast.relation.contract.CallbackEvidenceBasis
import io.github.amichne.kast.relation.contract.combined
import io.github.amichne.kast.relation.contract.evidence
import io.github.amichne.kast.symbol.contract.CanonicalCompilerSignature
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity

/** The weakest callback evidence that the answer used, with each set rule that closed one of its callback flows. */
internal fun QueryExecutionResult.callbackEvidence(): QueryCallbackEvidenceDocument =
    when (this) {
        is QueryExecutionResult.Complete -> result.callbackEvidence()
        is QueryExecutionResult.Qualified -> result.callbackEvidence()
        is QueryExecutionResult.Rejection -> CallbackEvidence.Unused.protocolDocument()
    }

internal fun QueryResult.callbackEvidence(): QueryCallbackEvidenceDocument =
    callbackEvidence(relationObservations, walkObservations)

internal fun QueryRetainedResult.callbackEvidence(): QueryCallbackEvidenceDocument =
    callbackEvidence(relationObservations, walkObservations)

private fun callbackEvidence(
    relations: List<QueryRelationObservation>,
    walks: List<QueryWalkObservation>,
): QueryCallbackEvidenceDocument =
    (relations.flatMap { relation ->
            relation.callbackObservations.map { it.evidence } + relation.callableObservations.map { it.evidence }
        } +
            walks.flatMap { walk ->
                walk.callbackObservations.map { it.observation.evidence } +
                    walk.callableObservations.map { it.observation.evidence }
            })
        .combined()
        .protocolDocument()

private fun CallbackEvidence.protocolDocument(): QueryCallbackEvidenceDocument =
    QueryCallbackEvidenceDocument(
        when (val basis = basis) {
            CallbackEvidenceBasis.Unused -> WeakestCallbackEvidenceDocument.Unused
            is CallbackEvidenceBasis.Weakest ->
                WeakestCallbackEvidenceDocument.Weakest(basis.evidence.protocolCallbackDocument())
        },
        appliedRules.map { it.protocolDocument() },
    )

private fun AppliedCallbackEffectRule.protocolDocument(): QueryCallbackEffectRuleUseDocument {
    // Dropping a use would erase the set basis of an answer that depends on it, so a rejection is a defect.
    val reference = rule.protocolRuleReference() ?: error("Admitted set rule $rule has no protocol form")
    val declaration = ProtocolText.parse(target.declarationText()).refinedOrDefect()
    val origin =
        when (val file = target.file) {
            is SymbolDiscoveryFileIdentity.Workspace -> QueryAppliedCallbackEffectOriginDocument.Workspace
            is SymbolDiscoveryFileIdentity.External ->
                QueryAppliedCallbackEffectOriginDocument.Library(ProtocolText.parse(file.url.value).refinedOrDefect())
        }
    return QueryCallbackEffectRuleUseDocument(
        reference,
        QueryAppliedCallbackEffectRuleDocument(reference.rule, declaration, origin),
    )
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

private fun <Value> Refinement<Value, *>.refinedOrDefect(): Value =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> error("Admitted rule evidence has no protocol form: $failure")
    }

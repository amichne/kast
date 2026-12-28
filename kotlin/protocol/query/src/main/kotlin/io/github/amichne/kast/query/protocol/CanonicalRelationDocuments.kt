package io.github.amichne.kast.query.protocol

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.*
import io.github.amichne.kast.relation.contract.*

fun RelationFact.protocolDocument(authority: QueryReferenceAuthority): RelationFactDocument? {
    val occurrenceStart = ProtocolOffset.parse(occurrence.range.startInclusive).refinedOrNull() ?: return null
    val occurrenceEnd = ProtocolOffset.parse(occurrence.range.endExclusive).refinedOrNull() ?: return null
    val occurrenceRange = SourceRangeDocument.create(occurrenceStart, occurrenceEnd).refinedOrNull() ?: return null
    val occurrenceSelector =
        when (
            val issued =
                authority.issueRangeCandidate(
                    subject.lease,
                    occurrence.file,
                    occurrence.range.startInclusive,
                    occurrence.range.endExclusive,
                )
        ) {
            is CandidateSelectorTokenIssuance.Issued -> issued.selector
            is CandidateSelectorTokenIssuance.Rejected -> return null
        }
    return RelationFactDocument(
        meaning = meaning.protocolDocument(),
        source = source.protocolDocument(authority) ?: return null,
        target = target.protocolDocument(authority) ?: return null,
        occurrence =
            RelationOccurrenceDocument(
                candidateSelector = occurrenceSelector,
                file = ProtocolText.parse(occurrence.file.stableValue).refinedOrNull() ?: return null,
                range = occurrenceRange,
            ),
        provenance = provenance.protocolDocument(),
        coverage = coverage.protocolDocument(),
        attribution = attribution.protocolDocument() ?: return null,
    )
}

/** A rule with no protocol form drops the fact, as an endpoint with no selector does. */
internal fun RelationCallerAttribution.protocolDocument(): RelationCallerAttributionDocument? =
    when (this) {
        RelationCallerAttribution.Lexical -> RelationCallerAttributionDocument.Lexical
        is RelationCallerAttribution.CallbackInvoker ->
            RelationCallerAttributionDocument.CallbackInvoker(rule.protocolRuleReference() ?: return null)
        is RelationCallerAttribution.CallbackInPlace ->
            RelationCallerAttributionDocument.CallbackInPlace(
                when (val proof = proof) {
                    CallbackInPlaceProof.CompilerScan -> CallbackInPlaceProofDocument.CompilerScan
                    CallbackInPlaceProof.BinaryContract -> CallbackInPlaceProofDocument.BinaryContract
                    is CallbackInPlaceProof.DeclaredEffect ->
                        CallbackInPlaceProofDocument.DeclaredEffect(proof.rule.protocolRuleReference() ?: return null)
                },
                evidence.protocolCallbackDocument(),
            )
        is RelationCallerAttribution.CallbackDeferred ->
            RelationCallerAttributionDocument.CallbackDeferred(evidence.protocolCallbackDocument())
    }

internal fun RelationEndpoint.protocolDocument(
    authority: QueryReferenceAuthority
): io.github.amichne.kast.protocol.contract.SymbolDocument? {
    val selector =
        when (val issued = authority.issueEndpoint(this)) {
            is RelationEndpointIssuance.Issued -> issued.selector
            is RelationEndpointIssuance.Rejected -> return null
        }
    return protocolDocument(selector)
}

fun RelationMeaning.protocolDocument(): RelationKindDocument =
    when (this) {
        RelationMeaning.References -> RelationKindDocument.REFERENCES
        RelationMeaning.Callers -> RelationKindDocument.CALLERS
        RelationMeaning.Callees -> RelationKindDocument.CALLEES
        RelationMeaning.Implementations -> RelationKindDocument.IMPLEMENTATIONS
        RelationMeaning.Inheritors -> RelationKindDocument.INHERITORS
        RelationMeaning.Overrides -> RelationKindDocument.OVERRIDES
        RelationMeaning.Supers -> RelationKindDocument.SUPERS
        RelationMeaning.TypeUses -> RelationKindDocument.TYPE_USES
    }

internal fun RelationProvenance.protocolDocument(): RelationProvenanceDocument =
    when (this) {
        RelationProvenance.K2_AUTHORED_SOURCE -> RelationProvenanceDocument.K2_AUTHORED_SOURCE
        RelationProvenance.K2_GENERATED_SOURCE -> RelationProvenanceDocument.K2_GENERATED_SOURCE
        RelationProvenance.K2_PROJECT_LIBRARY -> RelationProvenanceDocument.K2_PROJECT_LIBRARY
    }

internal fun RelationFactCoverage.protocolDocument(): RelationFactCoverageDocument =
    when (this) {
        RelationFactCoverage.EXACT_COMPILER_CONFIRMED -> RelationFactCoverageDocument.EXACT_COMPILER_CONFIRMED
    }

private fun <Value, Failure> Refinement<Value, Failure>.refinedOrNull(): Value? =
    when (this) {
        is Refinement.Refined -> value
        is Refinement.Rejected -> null
    }

fun RelationReferenceOccurrence.protocolDocument(
    authority: QueryReferenceAuthority
): RelationReferenceOccurrenceDocument? {
    val targetDocument = target.protocolDocument(authority) ?: return null
    val range =
        SourceRangeDocument.create(
                ProtocolOffset.parse(occurrence.range.startInclusive).refinedOrNull() ?: return null,
                ProtocolOffset.parse(occurrence.range.endExclusive).refinedOrNull() ?: return null,
            )
            .refinedOrNull() ?: return null
    val occurrenceSelector =
        when (
            val issued =
                authority.issueRangeCandidate(
                    target.lease,
                    occurrence.file,
                    occurrence.range.startInclusive,
                    occurrence.range.endExclusive,
                )
        ) {
            is CandidateSelectorTokenIssuance.Issued -> issued.selector
            is CandidateSelectorTokenIssuance.Rejected -> return null
        }
    val owner = ownership.protocolDocument(authority) ?: return null
    return RelationReferenceOccurrenceDocument(
        target = targetDocument,
        meaning = meaning.protocolDocument(),
        occurrence =
            RelationOccurrenceDocument(
                occurrenceSelector,
                ProtocolText.parse(occurrence.file.stableValue).refinedOrNull() ?: return null,
                range,
            ),
        context = context.protocolDocument(),
        usage = usage.protocolDocument(),
        ownership = owner,
        provenance = provenance.protocolDocument(),
        coverage = coverage.protocolDocument(),
    )
}

private fun RelationReferenceContext.protocolDocument(): RelationReferenceContextDocument =
    when (this) {
        RelationReferenceContext.IMPORT -> RelationReferenceContextDocument.IMPORT
        RelationReferenceContext.ALIASED_IMPORT -> RelationReferenceContextDocument.ALIASED_IMPORT
        RelationReferenceContext.TYPE -> RelationReferenceContextDocument.TYPE
        RelationReferenceContext.CODE -> RelationReferenceContextDocument.CODE
        RelationReferenceContext.CALLABLE_REFERENCE -> RelationReferenceContextDocument.CALLABLE_REFERENCE
        RelationReferenceContext.LABEL -> RelationReferenceContextDocument.LABEL
        RelationReferenceContext.COMPANION -> RelationReferenceContextDocument.COMPANION
        RelationReferenceContext.FILE_ANNOTATION -> RelationReferenceContextDocument.FILE_ANNOTATION
    }

private fun RelationReferenceUsage.protocolDocument(): RelationReferenceUsageDocument =
    when (this) {
        RelationReferenceUsage.CALL -> RelationReferenceUsageDocument.CALL
        RelationReferenceUsage.FUNCTION_VALUE -> RelationReferenceUsageDocument.FUNCTION_VALUE
        RelationReferenceUsage.DOCUMENTATION -> RelationReferenceUsageDocument.DOCUMENTATION
        RelationReferenceUsage.MENTION -> RelationReferenceUsageDocument.MENTION
    }

private fun RelationReferenceOwnership.protocolDocument(
    authority: QueryReferenceAuthority
): RelationReferenceOwnershipDocument? {
    return when (val proof = this) {
        is RelationReferenceOwnership.DeclarationOwned ->
            RelationReferenceOwnershipDocument.DeclarationOwned(
                proof.declaration.protocolDocument(authority) ?: return null
            )
        is RelationReferenceOwnership.LocalDeclarationOwned ->
            RelationReferenceOwnershipDocument.LocalDeclarationOwned(
                proof.local.protocolDocument(authority) ?: return null,
                proof.enclosing.protocolDocument(authority) ?: return null,
            )
        is RelationReferenceOwnership.FileScoped ->
            RelationReferenceOwnershipDocument.FileScoped(proof.context.protocolDocument())
        is RelationReferenceOwnership.Unavailable ->
            RelationReferenceOwnershipDocument.Unavailable(
                when (proof.cause) {
                    RelationOwnershipUnavailableCause.UNSUPPORTED_DECLARATION ->
                        RelationOwnershipUnavailableCauseDocument.UNSUPPORTED_DECLARATION
                    RelationOwnershipUnavailableCause.UNRESOLVED_DECLARATION ->
                        RelationOwnershipUnavailableCauseDocument.UNRESOLVED_DECLARATION
                    RelationOwnershipUnavailableCause.ENCLOSING_DECLARATION_UNAVAILABLE ->
                        RelationOwnershipUnavailableCauseDocument.ENCLOSING_DECLARATION_UNAVAILABLE
                }
            )
    }
}

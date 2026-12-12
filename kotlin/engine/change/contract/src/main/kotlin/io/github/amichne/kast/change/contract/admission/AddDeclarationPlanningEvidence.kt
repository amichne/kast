package io.github.amichne.kast.change.contract

import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckResult
import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationEndpoint
import io.github.amichne.kast.relation.contract.RelationFact
import io.github.amichne.kast.relation.contract.RelationMeaning
import io.github.amichne.kast.relation.contract.RelationReadPosition
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.symbol.contract.ExactDeclarationQualifiedIdentity
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.traversal.contract.TraversalPosition
import io.github.amichne.kast.traversal.contract.TraversalResult
import java.nio.charset.StandardCharsets
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

@JvmInline value class ChangePlanningEvidenceFingerprint internal constructor(val value: String)

/**
 * Complete, normalized detached evidence for one exact editable target.
 *
 * The retained variants carry their exact coverage proofs. No Boolean completion flag or reconstructed absence can
 * enter a plan.
 */
class CompleteChangePlanningEvidence
private constructor(
    val relations: List<RelationReadResult.Complete>,
    val traversals: List<TraversalResult.Complete>,
    val diagnostics: List<DiagnosticCheckResult.Complete>,
    val fingerprint: ChangePlanningEvidenceFingerprint,
) {
    companion object {
        /**
         * Proof transition: `(EditableMutationTarget, AddDeclarationPlanningEvidenceInput) ->
         * Refinement<CompleteChangePlanningEvidence, ChangePlanningFailure>`.
         *
         * Establishes non-empty, complete relation, traversal, and diagnostic evidence for the exact target selector,
         * file, root, and generation, normalized independently of input enumeration order. [ChangePlanningFailure] is
         * the closed expected failure. Raw compiler/platform evidence may enter only through the detached
         * read-operation boundaries; no raw extraction is permitted by planning.
         */
        internal fun admit(
            target: EditableMutationTarget,
            evidence: AddDeclarationPlanningEvidenceInput,
        ): Refinement<CompleteChangePlanningEvidence, ChangePlanningFailure> =
            admit(target.selector, target.file, evidence)

        /** Normalizes semantic evidence only; a selector alone never admits an editable target. */
        internal fun admit(
            selector: SymbolSelector,
            targetFile: SymbolDiscoveryFileIdentity.Workspace,
            evidence: AddDeclarationPlanningEvidenceInput,
        ): Refinement<CompleteChangePlanningEvidence, ChangePlanningFailure> {
            if (evidence.relations.isEmpty()) {
                return Refinement.Rejected(ChangePlanningFailure.RELATION_EVIDENCE_REQUIRED)
            }
            val relations =
                evidence.relations.map { result ->
                    result as? RelationReadResult.Complete
                        ?: return Refinement.Rejected(ChangePlanningFailure.RELATION_EVIDENCE_INCOMPLETE)
                }
            if (evidence.traversals.isEmpty()) {
                return Refinement.Rejected(ChangePlanningFailure.TRAVERSAL_EVIDENCE_REQUIRED)
            }
            val traversals =
                evidence.traversals.map { result ->
                    result as? TraversalResult.Complete
                        ?: return Refinement.Rejected(ChangePlanningFailure.TRAVERSAL_EVIDENCE_INCOMPLETE)
                }
            if (evidence.diagnostics.isEmpty()) {
                return Refinement.Rejected(ChangePlanningFailure.DIAGNOSTIC_EVIDENCE_REQUIRED)
            }
            val diagnostics =
                evidence.diagnostics.map { result ->
                    result as? DiagnosticCheckResult.Complete
                        ?: return Refinement.Rejected(ChangePlanningFailure.DIAGNOSTIC_EVIDENCE_INCOMPLETE)
                }
            if (
                relations.any { it.batch.request.subject.lease != selector.lease } ||
                    traversals.any { it.page.plan.start.lease != selector.lease } ||
                    diagnostics.any { it.batch.scope.lease != selector.lease }
            ) {
                return Refinement.Rejected(ChangePlanningFailure.EVIDENCE_LEASE_MISMATCH)
            }
            if (
                relations.any {
                    it.batch.request.subject.fingerprint.value != selector.fingerprint.value
                } ||
                    traversals.any {
                        it.page.plan.start.fingerprint != selector.fingerprint
                    } ||
                    diagnostics.any { result ->
                        result.batch.scope.files.none { file -> file.value == targetFile.path.value }
                    }
            ) {
                return Refinement.Rejected(ChangePlanningFailure.EVIDENCE_TARGET_MISMATCH)
            }
            val normalizedRelations = relations.sortedBy(::relationProjection)
            val normalizedTraversals = traversals.sortedBy(::traversalProjection)
            val normalizedDiagnostics = diagnostics.sortedBy(::diagnosticProjection)
            val canonical = CanonicalMaterial.build {
                normalizedRelations.forEach { utf16Field(relationProjection(it).material) }
                normalizedTraversals.forEach { utf16Field(traversalProjection(it).material) }
                normalizedDiagnostics.forEach { utf16Field(diagnosticProjection(it).material) }
            }
            return Refinement.Refined(
                CompleteChangePlanningEvidence(
                    normalizedRelations,
                    normalizedTraversals,
                    normalizedDiagnostics,
                    ChangePlanningEvidenceFingerprint(canonical.sha256Hex()),
                )
            )
        }

        internal fun admit(
            request: AddDeclarationPlanRequest
        ): Refinement<CompleteChangePlanningEvidence, ChangePlanningFailure> = admit(request.target, request.evidence)
    }
}

typealias CompleteAddDeclarationPlanningEvidence = CompleteChangePlanningEvidence

/** Canonical, restart-safe projection of every proof admitted by AddDeclaration planning. */
@Serializable
data class DurableAddDeclarationPlanningEvidence
internal constructor(
    val relations: List<DurableAddDeclarationRelationEvidence>,
    val traversals: List<ChangePlanningEvidenceProjection>,
    val diagnostics: List<ChangePlanningEvidenceProjection>,
    val fingerprint: ChangePlanningEvidenceFingerprintDocument,
    @Transient
    internal val relationDigestSemantics: StableRelationEvidenceSemantics = StableRelationEvidenceSemantics.SEMANTIC_V2,
) {
    companion object {
        /** Detaches complete compiler-grounded read evidence; it grants no read or write authority. */
        fun capture(
            selector: SymbolSelector,
            targetFile: SymbolDiscoveryFileIdentity.Workspace,
            evidence: AddDeclarationPlanningEvidenceInput,
        ): Refinement<DurableAddDeclarationPlanningEvidence, ChangePlanningFailure> =
            when (val admitted = CompleteChangePlanningEvidence.admit(selector, targetFile, evidence)) {
                is Refinement.Refined -> Refinement.Refined(from(admitted.value))
                is Refinement.Rejected -> admitted
            }

        internal fun from(evidence: CompleteChangePlanningEvidence): DurableAddDeclarationPlanningEvidence =
            DurableAddDeclarationPlanningEvidence(
                relations =
                    evidence.relations.map { result ->
                        DurableAddDeclarationRelationEvidence(
                            result.batch.request.meaning.durable(),
                            relationProjection(result),
                            result.stableDigest(),
                        )
                    },
                traversals =
                    evidence.traversals.map { result ->
                        traversalProjection(result)
                    },
                diagnostics =
                    evidence.diagnostics.map { result ->
                        diagnosticProjection(result)
                    },
                fingerprint = ChangePlanningEvidenceFingerprintDocument(evidence.fingerprint.value),
            )

        /** Restores canonical current-format historical evidence without admitting a semantic read. */
        fun restoreHistorical(
            evidence: DurableAddDeclarationPlanningEvidence
        ): Refinement<DurableAddDeclarationPlanningEvidence, DurablePlanningEvidenceFailure> =
            restore(
                relations = evidence.relations,
                traversals = evidence.traversals,
                diagnostics = evidence.diagnostics,
                fingerprint = evidence.fingerprint,
            )

        internal fun restore(
            relations: List<DurableAddDeclarationRelationEvidence>,
            traversals: List<ChangePlanningEvidenceProjection>,
            diagnostics: List<ChangePlanningEvidenceProjection>,
            fingerprint: ChangePlanningEvidenceFingerprintDocument,
            relationDigestSemantics: StableRelationEvidenceSemantics = StableRelationEvidenceSemantics.SEMANTIC_V2,
        ): Refinement<DurableAddDeclarationPlanningEvidence, DurablePlanningEvidenceFailure> {
            if (relations.isEmpty() || traversals.isEmpty() || diagnostics.isEmpty()) {
                return Refinement.Rejected(DurablePlanningEvidenceFailure.INCOMPLETE)
            }
            val relationProjections = relations.map { it.projection }
            val traversalProjections = traversals
            val diagnosticProjections = diagnostics
            if (
                relationProjections.any(ChangePlanningEvidenceProjection::isBlank) ||
                    traversalProjections.any(ChangePlanningEvidenceProjection::isBlank) ||
                    diagnosticProjections.any(ChangePlanningEvidenceProjection::isBlank) ||
                    relations.any { !SHA_256.matches(it.stableDigest.value) } ||
                    !SHA_256.matches(fingerprint.value)
            ) {
                return Refinement.Rejected(DurablePlanningEvidenceFailure.MALFORMED)
            }
            if (
                relationProjections != relationProjections.sorted() ||
                    traversalProjections != traversalProjections.sorted() ||
                    diagnosticProjections != diagnosticProjections.sorted()
            ) {
                return Refinement.Rejected(DurablePlanningEvidenceFailure.NOT_CANONICAL)
            }
            val canonical = CanonicalMaterial.build {
                relationProjections.forEach { utf16Field(it.material) }
                traversalProjections.forEach { utf16Field(it.material) }
                diagnosticProjections.forEach { utf16Field(it.material) }
            }
            if (canonical.sha256Hex() != fingerprint.value) {
                return Refinement.Rejected(DurablePlanningEvidenceFailure.FINGERPRINT_MISMATCH)
            }
            return Refinement.Refined(
                DurableAddDeclarationPlanningEvidence(
                    relations,
                    traversals,
                    diagnostics,
                    fingerprint,
                    relationDigestSemantics,
                )
            )
        }
    }
}

@Serializable @JvmInline value class ChangePlanningEvidenceFingerprintDocument internal constructor(val value: String)

enum class DurablePlanningEvidenceFailure {
    INCOMPLETE,
    MALFORMED,
    NOT_CANONICAL,
    FINGERPRINT_MISMATCH,
}

internal enum class StableRelationEvidenceSemantics {
    GENERATION_BOUND_V1,
    SEMANTIC_V2,
}

fun DurableAddDeclarationPlanningEvidence.matches(
    expected: DurableAddDeclarationRelationEvidence,
    result: RelationReadResult.Complete,
): Boolean =
    expected.meaning == result.batch.request.meaning.durable() &&
        expected.stableDigest ==
            when (relationDigestSemantics) {
                StableRelationEvidenceSemantics.GENERATION_BOUND_V1 -> result.generationBoundDigest()
                StableRelationEvidenceSemantics.SEMANTIC_V2 -> result.stableDigest()
            }

private fun RelationReadResult.Complete.generationBoundDigest(): StableRelationEvidenceDigest {
    val canonical = CanonicalMaterial.build {
        utf16Field(batch.request.meaning.canonicalKey())
        batch.facts.map(RelationFact::canonicalProjection).sorted().forEach(::utf16Field)
    }
    return StableRelationEvidenceDigest.fromProven(canonical.sha256Hex())
}

private fun RelationReadResult.Complete.stableDigest(): StableRelationEvidenceDigest {
    val canonical = buildString {
        appendPlanningField(batch.request.meaning.canonicalKey())
        batch.facts.map(RelationFact::stableSemanticProjection).sorted().forEach(::appendPlanningField)
    }
    return StableRelationEvidenceDigest.fromProven(sha256Hex(canonical.toByteArray(StandardCharsets.UTF_8)))
}

/** Generation-independent semantic edge identity used only for G0/G1 equivalence. */
private fun RelationFact.stableSemanticProjection(): String = buildString {
    appendPlanningField(meaning.canonicalKey())
    appendPlanningField(source.stableSemanticProjection())
    appendPlanningField(target.stableSemanticProjection())
    appendPlanningField(occurrence.file.stableValue)
    appendPlanningField(provenance.name)
    appendPlanningField(coverage.name)
}

private fun RelationEndpoint.stableSemanticProjection(): String = buildString {
    appendPlanningField(file.stableValue)
    appendPlanningField(name.value)
    when (val identity = qualifiedIdentity) {
        is ExactDeclarationQualifiedIdentity.Available -> {
            appendPlanningField("AVAILABLE")
            appendPlanningField(identity.value)
        }
        ExactDeclarationQualifiedIdentity.Unavailable -> appendPlanningField("UNAVAILABLE")
    }
    appendPlanningField(kind.name)
    appendPlanningField(compilerIdentity.value)
}

private fun RelationMeaning.durable(): AddDeclarationRelationMeaning =
    when (this) {
        RelationMeaning.References -> AddDeclarationRelationMeaning.REFERENCES
        RelationMeaning.Callers -> AddDeclarationRelationMeaning.CALLERS
        RelationMeaning.Callees -> AddDeclarationRelationMeaning.CALLEES
        RelationMeaning.Implementations -> AddDeclarationRelationMeaning.IMPLEMENTATIONS
        RelationMeaning.Inheritors -> AddDeclarationRelationMeaning.INHERITORS
        RelationMeaning.Overrides -> AddDeclarationRelationMeaning.OVERRIDES
        RelationMeaning.TypeUses -> AddDeclarationRelationMeaning.TYPE_USES
        RelationMeaning.Supers -> AddDeclarationRelationMeaning.SUPERS
    }

private val SHA_256 = Regex("[0-9a-f]{64}")

private fun relationProjection(result: RelationReadResult.Complete): ChangePlanningEvidenceProjection {
    val header = buildString {
        val request = result.batch.request
        appendPlanningField(request.subject.fingerprint.value)
        appendPlanningField(request.meaning.canonicalKey())
        appendPlanningField(
            when (val position = request.position) {
                RelationReadPosition.Start -> "START"
                is RelationReadPosition.Resume -> "RESUME:" + position.continuation.fingerprint.value
            }
        )
        when (val resources = request.budget.resources) {
            io.github.amichne.kast.kernel.ResourceBudget.RunnerControlled -> appendPlanningField("RUNNER_CONTROLLED")
            is io.github.amichne.kast.kernel.ResourceBudget.Bounded -> {
                appendPlanningField(resources.resultLimit.value.toString())
                appendPlanningField(resources.workUnitLimit.value.toString())
                appendPlanningField(resources.elapsedTimeLimit.value.toString())
            }
        }
        appendPlanningField(request.budget.returnedBytes.value.toString())
        appendPlanningField(result.batch.encodedBytes.value.toString())
        appendPlanningField(result.batch.examinedWorkUnits.value.toString())
        appendPlanningField(result.coverage.exactCount.value.toString())
    }
    return ChangePlanningEvidenceProjection.page(header, result.batch.facts, RelationFact::canonicalProjection)
}

private fun traversalProjection(result: TraversalResult.Complete): ChangePlanningEvidenceProjection {
    val header = buildString {
        val plan = result.page.plan
        appendPlanningField(plan.identity.value)
        appendPlanningField(
            when (val position = plan.position) {
                TraversalPosition.Start -> "START"
                is TraversalPosition.Resume -> "RESUME:" + position.continuation.fingerprint.value
            }
        )
        appendPlanningField(plan.budget.records.value.toString())
        appendPlanningField(plan.budget.returnedBytes.value.toString())
        when (val budget = plan.budget) {
            is io.github.amichne.kast.traversal.contract.TraversalBudget.RunnerControlled ->
                appendPlanningField("RUNNER_CONTROLLED")
            is io.github.amichne.kast.traversal.contract.TraversalBudget.Bounded -> {
                appendPlanningField(budget.workUnits.value.toString())
                appendPlanningField(budget.elapsedTime.value.toString())
            }
        }
        when (val extent = plan.budget.extent) {
            io.github.amichne.kast.traversal.contract.TraversalExtent.Exhaustive -> appendPlanningField("EXHAUSTIVE")
            is io.github.amichne.kast.traversal.contract.TraversalExtent.ThroughDepth -> {
                appendPlanningField(extent.maximumDepth.value.toString())
            }
        }
        when (val budget = plan.budget) {
            is io.github.amichne.kast.traversal.contract.TraversalBudget.RunnerControlled ->
                appendPlanningField("RUNNER_CONTROLLED")
            is io.github.amichne.kast.traversal.contract.TraversalBudget.Bounded ->
                appendPlanningField(budget.frontier.value.toString())
        }
        appendPlanningField(result.page.encodedBytes.value.toString())
        appendPlanningField(result.page.examinedWorkUnits.value.toString())
        appendPlanningField(result.page.elapsedMillis.value.toString())
        appendPlanningField(result.page.expandedFrontier.value.toString())
        appendPlanningField(result.coverage.exactRecordCount.value.toString())
    }
    return ChangePlanningEvidenceProjection.page(header, result.page.records) { it.canonicalProjection() }
}

private fun RelationMeaning.canonicalKey(): String =
    when (this) {
        RelationMeaning.References -> "REFERENCES"
        RelationMeaning.Callers -> "CALLERS"
        RelationMeaning.Callees -> "CALLEES"
        RelationMeaning.Implementations -> "IMPLEMENTATIONS"
        RelationMeaning.Inheritors -> "INHERITORS"
        RelationMeaning.Overrides -> "OVERRIDES"
        RelationMeaning.TypeUses -> "TYPE_USES"
        RelationMeaning.Supers -> "SUPERS"
    }

internal fun StringBuilder.appendPlanningField(value: String) {
    append(value.length)
    append(':')
    append(value)
}

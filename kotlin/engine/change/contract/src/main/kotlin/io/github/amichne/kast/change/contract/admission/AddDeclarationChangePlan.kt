@file:OptIn(io.github.amichne.kast.evidence.read.EvidenceCodec::class)

package io.github.amichne.kast.change.contract

import io.github.amichne.kast.evidence.read.CanonicalMaterial
import io.github.amichne.kast.evidence.read.CanonicalWriter
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash
import io.github.amichne.kast.workspace.contract.WorkspaceStateIdentity

/** Strong whole-request input whose required semantic evidence is complete and exact. */
class AdmittedAddDeclarationPlanInput
private constructor(
    val target: EditableMutationTarget,
    val declaration: AddDeclarationSourceText,
    val expectedSemanticDelta: ExpectedAddDeclarationDelta,
    val evidence: CompleteAddDeclarationPlanningEvidence,
) {
    companion object {
        /**
         * Proof transition: `AddDeclarationPlanRequest -> Refinement< AdmittedAddDeclarationPlanInput,
         * AddDeclarationPlanningFailure>`.
         *
         * Establishes an exact editable target, canonical declaration, expected semantic delta, and complete normalized
         * relation, traversal, and diagnostic evidence for the same target lease. [AddDeclarationPlanningFailure] is
         * the closed expected failure. Raw source text and semantic observations must already have crossed their typed
         * boundaries; this pure transition permits no raw extraction.
         */
        fun admit(
            request: AddDeclarationPlanRequest
        ): Refinement<AdmittedAddDeclarationPlanInput, AddDeclarationPlanningFailure> =
            when (val evidence = CompleteAddDeclarationPlanningEvidence.admit(request)) {
                is Refinement.Refined ->
                    Refinement.Refined(
                        AdmittedAddDeclarationPlanInput(
                            request.target,
                            request.declaration,
                            request.expectedSemanticDelta,
                            evidence.value,
                        )
                    )
                is Refinement.Rejected -> evidence
            }
    }
}

/** Exact immutable source preimage and published state captured by an admitted target. */
class AddDeclarationSourceSnapshot
private constructor(
    val lease: SemanticReadLease,
    val workspaceState: WorkspaceStateIdentity,
    val file: SymbolDiscoveryFileIdentity.Workspace,
    val content: WorkspaceSourceContentHash,
) {
    companion object {
        internal fun from(target: EditableMutationTarget): AddDeclarationSourceSnapshot =
            AddDeclarationSourceSnapshot(
                target.lease,
                target.workspaceState,
                target.file,
                target.content,
            )
    }
}

/** Closed planned edit families; KCS-015 permits exactly one declaration insertion. */
sealed interface AddDeclarationPlannedEdit {
    @ConsistentCopyVisibility
    data class InsertAfterDeclaration
    internal constructor(
        val file: SymbolDiscoveryFileIdentity.Workspace,
        val anchor: ExactDeclarationTextRange,
        val declaration: AddDeclarationSourceText,
    ) : AddDeclarationPlannedEdit

    @ConsistentCopyVisibility
    data class InsertIntoClassBody
    internal constructor(
        val file: SymbolDiscoveryFileIdentity.Workspace,
        val anchor: ExactDeclarationTextRange,
        val declaration: AddDeclarationSourceText,
    ) : AddDeclarationPlannedEdit
}

/**
 * Pure deterministic AddDeclaration plan.
 *
 * This value contains no write method or effect capability. Later admission must bind it to exact current repository
 * state before any physical adapter can act.
 */
class AddDeclarationChangePlan
private constructor(
    override val planId: AddDeclarationPlanId,
    val sourceSnapshot: AddDeclarationSourceSnapshot,
    val target: EditableMutationTarget,
    val evidence: DurableAddDeclarationPlanningEvidence,
    val plannedEdits: List<AddDeclarationPlannedEdit>,
    val expectedSemanticDelta: ExpectedAddDeclarationDelta,
    val requiredVerification: AddDeclarationVerificationContract,
) : ChangePlan {
    override val intent: ChangeIntent =
        ChangeIntent.AddDeclaration(
            target,
            when (val edit = plannedEdits.single()) {
                is AddDeclarationPlannedEdit.InsertAfterDeclaration -> edit.declaration
                is AddDeclarationPlannedEdit.InsertIntoClassBody -> edit.declaration
            },
            expectedSemanticDelta,
        )
    override val priorLease: SemanticReadLease
        get() = sourceSnapshot.lease

    override val workspaceState: WorkspaceStateIdentity
        get() = sourceSnapshot.workspaceState

    override val writes: PlannedMutationWriteSet =
        PlannedMutationWriteSet.singleton(
            PlannedMutationWrite(
                source = target.file,
                sourceRoot = target.sourceRoot,
                precondition = PlannedSourcePrecondition.Existing(sourceSnapshot.content),
                mutations = listOf(plannedEdits.single().sourceMutation()),
            )
        )

    companion object {
        /**
         * Proof transition: `AdmittedAddDeclarationPlanInput -> AddDeclarationChangePlan`.
         *
         * Establishes a detached plan whose identity covers the exact source snapshot, target, canonical insertion,
         * normalized complete evidence, expected semantic delta, and every closed verification obligation. There is no
         * expected failure because the input already carries complete planning proof. Raw declaration extraction is
         * permitted only at a later mutation adapter after separate mutation-authority admission.
         */
        fun issue(input: AdmittedAddDeclarationPlanInput): AddDeclarationChangePlan {
            val evidence = DurableAddDeclarationPlanningEvidence.from(input.evidence)
            val verification = AddDeclarationVerificationContract.forGeneration(input.target.lease.generation)
            return create(
                input.target,
                input.declaration,
                evidence,
                input.expectedSemanticDelta,
                verification,
            )
        }

        internal fun restore(
            expectedPlanId: AddDeclarationPlanId,
            target: EditableMutationTarget,
            declaration: AddDeclarationSourceText,
            evidence: DurableAddDeclarationPlanningEvidence,
            expectedSemanticDelta: ExpectedAddDeclarationDelta,
        ): Refinement<AddDeclarationChangePlan, HostedAddDeclarationPlanDecodeFailure> {
            val restored =
                create(
                    target,
                    declaration,
                    evidence,
                    expectedSemanticDelta,
                    AddDeclarationVerificationContract.forGeneration(target.lease.generation),
                )
            return if (restored.planId == expectedPlanId) {
                Refinement.Refined(restored)
            } else {
                Refinement.Rejected(HostedAddDeclarationPlanDecodeFailure.MALFORMED_OR_TAMPERED)
            }
        }

        private fun create(
            target: EditableMutationTarget,
            declaration: AddDeclarationSourceText,
            evidence: DurableAddDeclarationPlanningEvidence,
            expectedSemanticDelta: ExpectedAddDeclarationDelta,
            verification: AddDeclarationVerificationContract,
        ): AddDeclarationChangePlan {
            val edit =
                planAddDeclarationInsertion(
                    file = target.file,
                    range = target.range,
                    kind = target.selector.kind,
                    declaration = declaration,
                )
            val canonical = CanonicalMaterial.build {
                appendTarget(target)
                utf16Field(declaration.value)
                utf16Field(expectedSemanticDelta.packageName)
                utf16Field(expectedSemanticDelta.declarationName)
                utf16Field(expectedSemanticDelta.declarationKind.name)
                utf16Field(evidence.fingerprint.value)
                evidence.relations.forEach { relation ->
                    utf16Field(relation.meaning.name)
                    utf16Field(relation.stableDigest.value)
                }
                verification.obligations.forEach { obligation ->
                    utf16Field(obligation.name)
                }
            }
            return AddDeclarationChangePlan(
                planId = AddDeclarationPlanId.fromCanonicalIdentity(canonical),
                sourceSnapshot = AddDeclarationSourceSnapshot.from(target),
                target = target,
                evidence = evidence,
                plannedEdits = listOf(edit),
                expectedSemanticDelta = expectedSemanticDelta,
                requiredVerification = verification,
            )
        }

        private fun CanonicalWriter.appendTarget(target: EditableMutationTarget) {
            utf16Field(target.lease.workspaceRoot.value)
            utf16Field(target.lease.identity.revisionKey)
            utf16Field(target.workspaceState.value)
            utf16Field(target.file.path.value)
            utf16Field(target.content.value)
            utf16Field(target.sourceRoot.location.value)
            utf16Field(target.owner.module.value)
            utf16Field(target.owner.project.buildRoot.value)
            utf16Field(target.owner.project.projectPath.value)
            utf16Field(target.owner.sourceSet.value)
            utf16Field(target.selector.fingerprint.value)
            utf16Field(target.range.startInclusive.toString())
            utf16Field(target.range.endExclusive.toString())
        }
    }
}

sealed interface AddDeclarationPlanResult {
    data class Planned(val plan: AddDeclarationChangePlan) : AddDeclarationPlanResult

    data class Rejected(val failure: AddDeclarationPlanningFailure) : AddDeclarationPlanResult
}

/** Public pure `change.plan` boundary for the AddDeclaration intent. */
fun interface AddDeclarationPlanOperations {
    /**
     * Proof transition: `AddDeclarationPlanRequest -> AddDeclarationPlanResult`.
     *
     * Produces a deterministic plan only when the target and all required detached evidence refine to
     * [AdmittedAddDeclarationPlanInput]. [AddDeclarationPlanningFailure] is the closed expected failure. Raw source and
     * compiler values remain outside this pure operation boundary.
     */
    fun plan(request: AddDeclarationPlanRequest): AddDeclarationPlanResult
}

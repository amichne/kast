package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.AddDeclarationChangePlan
import io.github.amichne.kast.change.contract.PlannedMutationWrite
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.SemanticReadLease
import io.github.amichne.kast.workspace.contract.SourceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceStateIdentity

/** Exact relationship between a durable plan publication and the publication used to apply it. */
enum class MutationPlanPublicationRelationship {
    EXACT,
    REVALIDATED_SUCCESSOR,
}

/**
 * Proof that one durable plan remained physically applicable at one exact workspace publication.
 *
 * A successor relationship is available only after the admission service has re-established the exact planned target,
 * precondition, authored source root, owner, and singleton write scope. The actual pre-apply lease is retained so
 * publication and verification remain causally bound to the write even when the plan was created before an IDE restart.
 */
class MutationPlanPublication
private constructor(
    val plannedLease: SemanticReadLease,
    val plannedState: WorkspaceStateIdentity,
    val applicationLease: SemanticReadLease,
    val applicationState: WorkspaceStateIdentity,
    val relationship: MutationPlanPublicationRelationship,
    write: PlannedMutationWrite,
) {
    val source = write.source
    val sourceRoot = write.sourceRoot
    val precondition = write.precondition

    companion object {
        internal fun admit(
            request: AddDeclarationApplyRequest,
            sourceRoot: SourceRoot,
            write: ExactAdmittedSourceWrite,
        ): Refinement<MutationPlanPublication, MutationAdmissionFailure> {
            val plan = request.plan
            val plannedWrite =
                plan.writes.entries.singleOrNull()
                    ?: return Refinement.Rejected(MutationAdmissionFailure.UNPLANNED_WRITE_SET)
            if (plan.priorLease.workspaceRoot != request.workspace.root) {
                return Refinement.Rejected(MutationAdmissionFailure.WRONG_ROOT)
            }
            if (request.workspace.generation < plan.priorLease.generation) {
                return Refinement.Rejected(MutationAdmissionFailure.STALE_GENERATION)
            }
            if (
                request.workspace.generation == plan.priorLease.generation &&
                    request.workspace.sourceState != plan.workspaceState
            ) {
                return Refinement.Rejected(MutationAdmissionFailure.STALE_SOURCE_STATE)
            }
            if (request.workspace.readLease != plan.priorLease && plan !is AddDeclarationChangePlan) {
                return Refinement.Rejected(MutationAdmissionFailure.STALE_GENERATION)
            }
            if (write.source != plannedWrite.source || sourceRoot != plannedWrite.sourceRoot) {
                return Refinement.Rejected(MutationAdmissionFailure.WRONG_SOURCE_ROOT_OWNER)
            }
            val relationship =
                if (
                    request.workspace.readLease == plan.priorLease &&
                        request.workspace.sourceState == plan.workspaceState
                ) {
                    MutationPlanPublicationRelationship.EXACT
                } else {
                    MutationPlanPublicationRelationship.REVALIDATED_SUCCESSOR
                }
            return Refinement.Refined(
                MutationPlanPublication(
                    plannedLease = plan.priorLease,
                    plannedState = plan.workspaceState,
                    applicationLease = request.workspace.readLease,
                    applicationState = request.workspace.sourceState,
                    relationship = relationship,
                    write = plannedWrite,
                )
            )
        }

        internal fun restore(
            plan: io.github.amichne.kast.change.contract.ChangePlan,
            applicationLease: SemanticReadLease,
            applicationState: WorkspaceStateIdentity,
        ): Refinement<MutationPlanPublication, MutationPlanPublicationRestorationFailure> {
            val write =
                plan.writes.entries.singleOrNull()
                    ?: return Refinement.Rejected(MutationPlanPublicationRestorationFailure.WRITE_SET_NOT_SINGLETON)
            if (applicationLease.workspaceRoot != plan.priorLease.workspaceRoot) {
                return Refinement.Rejected(MutationPlanPublicationRestorationFailure.APPLICATION_ROOT_MISMATCH)
            }
            if (applicationLease.generation < plan.priorLease.generation) {
                return Refinement.Rejected(MutationPlanPublicationRestorationFailure.APPLICATION_GENERATION_STALE)
            }
            if (applicationLease.generation == plan.priorLease.generation && applicationState != plan.workspaceState) {
                return Refinement.Rejected(MutationPlanPublicationRestorationFailure.APPLICATION_STATE_MISMATCH)
            }
            if (applicationLease != plan.priorLease && plan !is AddDeclarationChangePlan) {
                return Refinement.Rejected(MutationPlanPublicationRestorationFailure.APPLICATION_SUCCESSOR_UNSUPPORTED)
            }
            val relationship =
                if (applicationLease == plan.priorLease && applicationState == plan.workspaceState) {
                    MutationPlanPublicationRelationship.EXACT
                } else {
                    MutationPlanPublicationRelationship.REVALIDATED_SUCCESSOR
                }
            return Refinement.Refined(
                MutationPlanPublication(
                    plannedLease = plan.priorLease,
                    plannedState = plan.workspaceState,
                    applicationLease = applicationLease,
                    applicationState = applicationState,
                    relationship = relationship,
                    write = write,
                )
            )
        }
    }
}

enum class MutationPlanPublicationRestorationFailure {
    WRITE_SET_NOT_SINGLETON,
    APPLICATION_ROOT_MISMATCH,
    APPLICATION_GENERATION_STALE,
    APPLICATION_STATE_MISMATCH,
    APPLICATION_SUCCESSOR_UNSUPPORTED,
}

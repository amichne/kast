package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.PlannedMutationWrite
import io.github.amichne.kast.change.contract.PlannedSourcePrecondition
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.SourceRoot
import io.github.amichne.kast.workspace.contract.SourceRootProvenance

/** Finite reasons current repository state cannot become source-mutation authority. */
enum class MutationAdmissionFailure {
    WRONG_ROOT,
    STALE_GENERATION,
    STALE_SOURCE_STATE,
    SOURCE_CONTENT_CHANGED,
    OUT_OF_SCOPE,
    GENERATED_TARGET,
    UNKNOWN_TARGET_PROVENANCE,
    WRONG_SOURCE_ROOT_OWNER,
    TARGET_READ_ONLY,
    UNPLANNED_WRITE_SET,
    EMPTY_MUTATION_SET,
    MUTATION_OVERLAP,
    MUTATION_OUT_OF_BOUNDS,
    MUTATION_PREIMAGE_MISMATCH,
    MUTATION_KIND_MISMATCH,
    SOURCE_PRECONDITION_MISMATCH,
    SOURCE_HASH_UNREPRESENTABLE,
}

internal class ExactAdmittedSourceWrite(
    val source: SymbolDiscoveryFileIdentity.Workspace,
    val preimage: ObservedMutationPrecondition,
    val postimage: DerivedMutationPostimage,
)

/** Pure candidate carrying every current-state proof except durable pre-write recovery. */
internal class AdmittedMutation(
    val request: AddDeclarationApplyRequest,
    val observation: ObservedMutationPrecondition,
    val sourceRoot: SourceRoot,
    val write: ExactAdmittedSourceWrite,
    val publication: MutationPlanPublication,
)

/** Pure KCS-017 admission from a detached plan and current source observation. */
internal class MutationAdmissionService(private val paths: MutationPathSyntax) {
    /**
     * Proof transition: `(ChangeApplyRequest, ObservedMutationPrecondition) -> Refinement< AdmittedMutation,
     * MutationAdmissionFailure>`.
     *
     * Establishes one exact root, a current or strictly newer revalidated publication, content image, uniquely owned
     * authored source root, writable target, exact caller scope, planned semantic transformations, and exact derived
     * postimage. [MutationAdmissionFailure] is the closed expected failure. Raw source extraction is prohibited here
     * and remains confined to the physical source boundary.
     */
    fun admit(
        request: AddDeclarationApplyRequest,
        observed: ObservedMutationPrecondition,
    ): Refinement<AdmittedMutation, MutationAdmissionFailure> {
        val plan = request.plan
        val workspace = request.workspace
        if (plan.priorLease.workspaceRoot != workspace.root || request.writeScope.root != workspace.root) {
            return rejected(MutationAdmissionFailure.WRONG_ROOT)
        }
        val currentRoot =
            when (val root = currentSourceRoot(request)) {
                is Refinement.Refined -> root.value
                is Refinement.Rejected -> return root
            }
        val plannedWrite =
            plan.writes.entries.singleOrNull() ?: return rejected(MutationAdmissionFailure.UNPLANNED_WRITE_SET)
        when (
            val checked =
                admitWrite(
                    request = request,
                    currentRoot = currentRoot,
                    plannedWrite = plannedWrite,
                    observed = observed,
                )
        ) {
            is Refinement.Rejected -> return checked
            is Refinement.Refined -> Unit
        }
        val postimage =
            when (val derived = DerivedMutationPostimage.derive(observed, plannedWrite.mutations)) {
                is Refinement.Refined -> derived.value
                is Refinement.Rejected -> return derived
            }
        val write = ExactAdmittedSourceWrite(plannedWrite.source, observed, postimage)
        val publication =
            when (val admitted = MutationPlanPublication.admit(request, currentRoot, write)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return admitted
            }
        return Refinement.Refined(
            AdmittedMutation(
                request = request,
                observation = observed,
                sourceRoot = currentRoot,
                write = write,
                publication = publication,
            )
        )
    }

    private fun admitWrite(
        request: ChangeApplyRequest,
        currentRoot: SourceRoot,
        plannedWrite: PlannedMutationWrite,
        observed: ObservedMutationPrecondition,
    ): Refinement<Unit, MutationAdmissionFailure> {
        when (currentRoot.provenance) {
            SourceRootProvenance.Authored -> Unit
            SourceRootProvenance.Generated -> return rejected(MutationAdmissionFailure.GENERATED_TARGET)
            is SourceRootProvenance.Unknown -> return rejected(MutationAdmissionFailure.UNKNOWN_TARGET_PROVENANCE)
        }
        if (currentRoot != plannedWrite.sourceRoot) {
            return rejected(MutationAdmissionFailure.WRONG_SOURCE_ROOT_OWNER)
        }
        if (plannedWrite.source !in request.writeScope.sources) {
            return rejected(MutationAdmissionFailure.OUT_OF_SCOPE)
        }
        if (request.writeScope.sources != setOf(plannedWrite.source)) {
            return rejected(MutationAdmissionFailure.UNPLANNED_WRITE_SET)
        }
        if (observed.source != plannedWrite.source) {
            return rejected(MutationAdmissionFailure.UNPLANNED_WRITE_SET)
        }
        return validatePrecondition(plannedWrite.precondition, observed)
    }

    private fun validatePrecondition(
        expected: PlannedSourcePrecondition,
        observed: ObservedMutationPrecondition,
    ): Refinement<Unit, MutationAdmissionFailure> {
        when (expected) {
            is PlannedSourcePrecondition.Existing -> {
                if (observed !is ObservedMutationSource) {
                    return rejected(MutationAdmissionFailure.SOURCE_PRECONDITION_MISMATCH)
                }
                if (observed.content != expected.content) {
                    return rejected(MutationAdmissionFailure.SOURCE_CONTENT_CHANGED)
                }
            }
            PlannedSourcePrecondition.Absent ->
                if (observed !is ObservedAbsentMutationSource) {
                    return rejected(MutationAdmissionFailure.SOURCE_PRECONDITION_MISMATCH)
                }
        }
        if (observed.access != SourceWriteAccess.Writable) {
            return rejected(MutationAdmissionFailure.TARGET_READ_ONLY)
        }
        return Refinement.Refined(Unit)
    }

    /**
     * Proof transition: `ChangeApplyRequest -> Refinement<SourceRoot, MutationAdmissionFailure>`.
     *
     * Establishes one current source root at the plan's exact modeled location and proves that the target remains
     * strictly contained by it. [MutationAdmissionFailure] closes ambiguous, absent, or escaped ownership. Raw path
     * interpretation is confined to this pure admission boundary and no path handle leaves it.
     */
    private fun currentSourceRoot(
        request: AddDeclarationApplyRequest
    ): Refinement<SourceRoot, MutationAdmissionFailure> {
        val plan = request.plan
        val plannedWrite =
            plan.writes.entries.singleOrNull() ?: return rejected(MutationAdmissionFailure.UNPLANNED_WRITE_SET)
        val matching =
            request.workspace.sourceRoots.filter { root ->
                root.location == plannedWrite.sourceRoot.location
            }
        if (matching.size != 1) {
            return rejected(MutationAdmissionFailure.WRONG_SOURCE_ROOT_OWNER)
        }
        val root = matching.single()
        if (!paths.strictlyContains(request.workspace.root, root, plannedWrite.source)) {
            return rejected(MutationAdmissionFailure.WRONG_SOURCE_ROOT_OWNER)
        }
        return Refinement.Refined(root)
    }

    private fun rejected(failure: MutationAdmissionFailure): Refinement.Rejected<MutationAdmissionFailure> =
        Refinement.Rejected(failure)
}

package io.github.amichne.kast.runtime.hosted.effects

import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.AdmittedDeclaredEffectSets
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetIngress
import io.github.amichne.kast.protocol.contract.QueryAppliedDeclaredEffectSetDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetFailureDocument
import io.github.amichne.kast.protocol.contract.QueryDeclaredEffectSetsDocument
import io.github.amichne.kast.protocol.contract.QueryProofModelDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects
import io.github.amichne.kast.relation.intellij.IntellijCallbackEffectRuleBinder
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path

/** The sets a request selects, loaded but not yet bound to declarations. */
internal sealed interface HostedCallbackEffectSelection {
    val request: QueryRunRequest

    /** No set applies: the request reads no set file and keeps the static basis. */
    data class Unselected(override val request: QueryRunRequest) : HostedCallbackEffectSelection

    data class Selected(override val request: QueryRunRequest.Run, val sets: AdmittedDeclaredEffectSets) :
        HostedCallbackEffectSelection
}

/** A request with the rules its relation reads apply. */
internal data class HostedCallbackEffectAdmission(val request: QueryRunRequest, val effects: DeclaredCallbackEffects)

/**
 * Loads the sets a run selects before any semantic work. A run without a selection reads no set file and keeps the
 * static basis; a set failure rejects the run before execution.
 */
internal fun QueryRunRequest.admitDeclaredEffectSets(
    workspaceRoot: Path
): Refinement<HostedCallbackEffectSelection, QueryRunRejection> =
    when (this) {
        is QueryRunRequest.Run ->
            when (val selected = declaredEffects) {
                null -> Refinement.Refined(HostedCallbackEffectSelection.Unselected(this))
                is QueryDeclaredEffectSetsDocument ->
                    when (
                        val loaded =
                            DeclaredEffectSetIngress.load(
                                HostedDeclaredEffectSetFiles(workspaceRoot),
                                selected.selection(),
                            )
                    ) {
                        is Refinement.Refined ->
                            Refinement.Refined(
                                HostedCallbackEffectSelection.Selected(
                                    copy(completionBasis = completionBasis.union(loaded.value.basis())),
                                    loaded.value,
                                )
                            )
                        is Refinement.Rejected -> rejected(QueryDeclaredEffectSetFailureDocument.from(loaded.failure))
                    }
            }
        is QueryRunRequest.Resume,
        is QueryRunRequest.ReadResult -> Refinement.Refined(HostedCallbackEffectSelection.Unselected(this))
    }

/** Binds every selected rule through K2 on the current read; one unbound rule rejects the whole run. */
internal suspend fun HostedCallbackEffectSelection.bind(
    project: Project,
    workspaceRoot: CanonicalWorkspaceRoot,
): Refinement<HostedCallbackEffectAdmission, QueryRunRejection> =
    when (this) {
        is HostedCallbackEffectSelection.Unselected ->
            Refinement.Refined(HostedCallbackEffectAdmission(request, DeclaredCallbackEffects.None))
        is HostedCallbackEffectSelection.Selected ->
            when (val bound = IntellijCallbackEffectRuleBinder.bind(project, workspaceRoot, sets)) {
                is Refinement.Refined -> Refinement.Refined(HostedCallbackEffectAdmission(request, bound.value))
                is Refinement.Rejected -> rejected(bound.failure)
            }
    }

private fun rejected(failure: QueryDeclaredEffectSetFailureDocument) =
    Refinement.Rejected(QueryRunRejection.DeclaredEffectSetRejected(failure))

/** Every applied set is named in the basis; the rules that changed the answer are added from the evidence. */
private fun AdmittedDeclaredEffectSets.basis(): QueryProofModelDocument =
    QueryProofModelDocument.declaredEffects(sets.map { QueryAppliedDeclaredEffectSetDocument.from(it, emptySet()) })

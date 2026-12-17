package io.github.amichne.kast.runtime.hosted.packs

import com.intellij.openapi.project.Project
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.AdmittedCallbackEffectPacks
import io.github.amichne.kast.protocol.contract.CallbackEffectPackIngress
import io.github.amichne.kast.protocol.contract.QueryAppliedCallbackEffectPackDocument
import io.github.amichne.kast.protocol.contract.QueryCallbackEffectPackFailureDocument
import io.github.amichne.kast.protocol.contract.QueryCompletionDocument
import io.github.amichne.kast.protocol.contract.QueryRunRejection
import io.github.amichne.kast.protocol.contract.QueryRunRequest
import io.github.amichne.kast.relation.contract.DeclaredCallbackEffects
import io.github.amichne.kast.relation.intellij.IntellijCallbackEffectRuleBinder
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import java.nio.file.Path

/** The packs a request selects, loaded but not yet bound to declarations. */
internal sealed interface HostedCallbackEffectSelection {
    val request: QueryRunRequest

    /** No pack applies: the request reads no pack file and keeps the static basis. */
    data class Unselected(override val request: QueryRunRequest) : HostedCallbackEffectSelection

    data class Selected(override val request: QueryRunRequest.Run, val packs: AdmittedCallbackEffectPacks) :
        HostedCallbackEffectSelection
}

/** A request with the rules its relation reads apply. */
internal data class HostedCallbackEffectAdmission(val request: QueryRunRequest, val effects: DeclaredCallbackEffects)

/**
 * Loads the packs a run selects before any semantic work. A run without a selection reads no pack file and keeps the
 * static basis; a pack failure rejects the run before execution.
 */
internal fun QueryRunRequest.admitCallbackEffectPacks(
    workspaceRoot: Path
): Refinement<HostedCallbackEffectSelection, QueryRunRejection> =
    when (this) {
        is QueryRunRequest.Run ->
            when (val selected = packs) {
                null -> Refinement.Refined(HostedCallbackEffectSelection.Unselected(this))
                else ->
                    when (
                        val loaded =
                            CallbackEffectPackIngress.load(
                                HostedCallbackEffectPackFiles(workspaceRoot),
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
                        is Refinement.Rejected -> rejected(QueryCallbackEffectPackFailureDocument.from(loaded.failure))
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
            when (val bound = IntellijCallbackEffectRuleBinder.bind(project, workspaceRoot, packs)) {
                is Refinement.Refined -> Refinement.Refined(HostedCallbackEffectAdmission(request, bound.value))
                is Refinement.Rejected -> rejected(bound.failure)
            }
    }

private fun rejected(failure: QueryCallbackEffectPackFailureDocument) =
    Refinement.Rejected(QueryRunRejection.CallbackEffectPackRejected(failure))

/** Every applied pack is named in the basis; the rules that changed the answer are added from the evidence. */
private fun AdmittedCallbackEffectPacks.basis(): QueryCompletionDocument =
    QueryCompletionDocument.declaredEffects(packs.map { QueryAppliedCallbackEffectPackDocument.from(it, emptySet()) })

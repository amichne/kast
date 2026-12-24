package io.github.amichne.kast.change.plan

import io.github.amichne.kast.change.contract.AdmittedLiveAddDeclarationPlanInput
import io.github.amichne.kast.change.contract.LiveAddDeclarationChangePlan
import io.github.amichne.kast.change.contract.LiveAddDeclarationPlanRequest
import io.github.amichne.kast.change.contract.LiveAddDeclarationPlanResult
import io.github.amichne.kast.kernel.Refinement

/** Pure AddDeclaration planner; it owns no physical capability or mutable state. */
class PureAddDeclarationPlanningService {
    /** Consumes live admission only to produce detached proof; no write capability is created. */
    fun plan(request: LiveAddDeclarationPlanRequest): LiveAddDeclarationPlanResult =
        when (val admitted = AdmittedLiveAddDeclarationPlanInput.admit(request)) {
            is Refinement.Refined ->
                LiveAddDeclarationPlanResult.Planned(LiveAddDeclarationChangePlan.issue(admitted.value))
            is Refinement.Rejected -> LiveAddDeclarationPlanResult.Rejected(admitted.failure)
        }
}

package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.contract.LiveAddDeclarationChangePlan
import io.github.amichne.kast.change.contract.LivePlannedRelationRead
import io.github.amichne.kast.change.contract.LivePlannedTraversal
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckRequest
import io.github.amichne.kast.diagnostic.contract.DiagnosticOperations
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationOperations
import io.github.amichne.kast.relation.contract.RelationRequest
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.traversal.contract.TraversalOperations
import io.github.amichne.kast.traversal.contract.TraversalPlan
import io.github.amichne.kast.workspace.contract.LiveSemanticReadAuthority
import java.nio.file.Path

/** Narrow semantic services bound by the caller to one current original-owner read context. */
data class LiveAddDeclarationVerificationPorts(
    val relations: RelationOperations,
    val traversals: TraversalOperations,
    val diagnostics: DiagnosticOperations,
)

/** Runs every retained request with its original budget and scope, under the current compiler anchor. */
object LiveAddDeclarationVerificationReplay {
    fun bind(
        current: LiveSemanticReadAuthority,
        ports: LiveAddDeclarationVerificationPorts,
    ): LiveAddDeclarationReplay = LiveAddDeclarationReplay { plan, anchor ->
        if (anchor.lease !== current || current.isUnavailable()) return@LiveAddDeclarationReplay unavailable()
        val original = plan.basis.observation.reference
        if (current.workspaceRoot != original.workspaceRoot || current.reference.host != original.host) {
            return@LiveAddDeclarationReplay Refinement.Rejected(LiveVerificationFailure.ORIGINAL_OWNER_MISMATCH)
        }
        if (!matchesTarget(plan, anchor)) {
            return@LiveAddDeclarationReplay Refinement.Rejected(LiveVerificationFailure.COMPILER_OBSERVATION_REJECTED)
        }
        observe(plan, anchor, ports)
    }

    private suspend fun observe(
        plan: LiveAddDeclarationChangePlan,
        anchor: SymbolSelector,
        ports: LiveAddDeclarationVerificationPorts,
    ): Refinement<LiveAddDeclarationReplayedEvidence, LiveVerificationFailure> {
        val live = anchor.lease as? LiveSemanticReadAuthority ?: return unavailable()
        val relations =
            plan.verificationScope.relations.map { read ->
                if (live.isUnavailable()) return unavailable()
                ports.relations.read(request(anchor, read))
            }
        val traversals =
            plan.verificationScope.traversals.map { replay ->
                if (live.isUnavailable()) return unavailable()
                val request =
                    when (val admitted = traversal(anchor, replay)) {
                        is Refinement.Refined -> admitted.value
                        is Refinement.Rejected ->
                            return Refinement.Rejected(LiveVerificationFailure.TRAVERSAL_EVIDENCE_REJECTED)
                    }
                ports.traversals.run(request)
            }
        val diagnostics =
            plan.verificationScope.diagnostics.map { replay ->
                val scope =
                    when (
                        val admitted =
                            DiagnosticScope.fromCanonicalPaths(anchor.lease, replay.files.map { Path.of(it.value) })
                    ) {
                        is Refinement.Refined -> admitted.value
                        is Refinement.Rejected ->
                            return Refinement.Rejected(LiveVerificationFailure.DIAGNOSTIC_EVIDENCE_REJECTED)
                    }
                if (live.isUnavailable()) return unavailable()
                ports.diagnostics.check(DiagnosticCheckRequest(scope))
            }
        if (live.isUnavailable()) return unavailable()
        return Refinement.Refined(LiveAddDeclarationReplayedEvidence(relations, traversals, diagnostics))
    }

    private fun matchesTarget(plan: LiveAddDeclarationChangePlan, anchor: SymbolSelector): Boolean =
        anchor.scope == plan.target.scope &&
            anchor.constraints == plan.target.constraints &&
            CompilerReobservedMutationAnchor.admit(
                plan.target.evidence,
                CompilerGroundedSymbolEvidence.fromSelector(anchor),
            ) is Refinement.Refined

    private fun request(anchor: SymbolSelector, read: LivePlannedRelationRead) =
        RelationRequest.start(
            selector = anchor,
            meaning = read.meaning,
            budget = read.budget,
            boundary = read.boundary,
        )

    private fun traversal(anchor: SymbolSelector, replay: LivePlannedTraversal) =
        TraversalPlan.start(
            selector = anchor,
            meaning = replay.meaning,
            budget = replay.budget,
            expansion = replay.expansion,
        )

    private fun LiveSemanticReadAuthority.isUnavailable(): Boolean = withCurrentOwner { Unit } is Refinement.Rejected

    private fun unavailable() = Refinement.Rejected(LiveVerificationFailure.CURRENT_STATE_UNAVAILABLE)
}

package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.contract.LiveAddDeclarationChangePlan
import io.github.amichne.kast.diagnostic.contract.DiagnosticCheckRequest
import io.github.amichne.kast.diagnostic.contract.DiagnosticOperations
import io.github.amichne.kast.diagnostic.contract.DiagnosticScope
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.relation.contract.RelationBudget
import io.github.amichne.kast.relation.contract.RelationOperations
import io.github.amichne.kast.relation.contract.RelationReadResult
import io.github.amichne.kast.symbol.contract.CompilerGroundedSymbolEvidence
import io.github.amichne.kast.symbol.contract.SymbolSelector
import io.github.amichne.kast.workspace.contract.LiveSemanticReadAuthority
import java.nio.file.Path

/**
 * Narrow semantic services bound by the caller to one current original-owner read context. [bindingBudget] limits the
 * read of the references to each introduced declaration.
 */
data class LiveAddDeclarationVerificationPorts(
    val relations: RelationOperations,
    val bindingBudget: RelationBudget,
    val diagnostics: DiagnosticOperations,
)

/** Reads the diagnostics of the planned scope and each reference to the introduced declarations, after the write. */
object LiveAddDeclarationVerificationReplay {
    fun bind(
        current: LiveSemanticReadAuthority,
        ports: LiveAddDeclarationVerificationPorts,
    ): LiveAddDeclarationReplay = LiveAddDeclarationReplay { plan, anchor, introduced ->
        if ((listOf(anchor) + introduced.all).any { it.lease !== current } || current.isUnavailable()) {
            return@LiveAddDeclarationReplay unavailable()
        }
        val original = plan.basis.observation.reference
        if (current.workspaceRoot != original.workspaceRoot || current.reference.host != original.host) {
            return@LiveAddDeclarationReplay Refinement.Rejected(LiveVerificationFailure.ORIGINAL_OWNER_MISMATCH)
        }
        if (!matchesTarget(plan, anchor)) {
            return@LiveAddDeclarationReplay Refinement.Rejected(LiveVerificationFailure.COMPILER_OBSERVATION_REJECTED)
        }
        observe(plan, anchor, introduced, ports)
    }

    private suspend fun observe(
        plan: LiveAddDeclarationChangePlan,
        anchor: SymbolSelector,
        introduced: IntroducedDeclarations,
        ports: LiveAddDeclarationVerificationPorts,
    ): Refinement<LiveAddDeclarationReplayedEvidence, LiveVerificationFailure> {
        val live = anchor.lease as? LiveSemanticReadAuthority ?: return unavailable()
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
        val captures =
            when (val read = captures(introduced, live, ports)) {
                is Refinement.Refined -> read.value
                is Refinement.Rejected -> return read
            }
        if (live.isUnavailable()) return unavailable()
        return Refinement.Refined(LiveAddDeclarationReplayedEvidence(diagnostics, captures))
    }

    /** One read of the references to each introduced declaration. */
    private suspend fun captures(
        introduced: IntroducedDeclarations,
        live: LiveSemanticReadAuthority,
        ports: LiveAddDeclarationVerificationPorts,
    ): Refinement<List<RelationReadResult>, LiveVerificationFailure> {
        val captures = mutableListOf<RelationReadResult>()
        for (declaration in introduced.all) {
            if (live.isUnavailable()) return unavailable()
            captures += ports.relations.read(PreservedBindings.request(declaration, ports.bindingBudget))
        }
        return Refinement.Refined(captures)
    }

    private fun matchesTarget(plan: LiveAddDeclarationChangePlan, anchor: SymbolSelector): Boolean =
        anchor.scope == plan.target.scope &&
            anchor.constraints == plan.target.constraints &&
            CompilerReobservedMutationAnchor.admit(
                plan.target.evidence,
                CompilerGroundedSymbolEvidence.fromSelector(anchor),
            ) is Refinement.Refined

    private fun LiveSemanticReadAuthority.isUnavailable(): Boolean = withCurrentOwner { Unit } is Refinement.Rejected

    private fun unavailable() = Refinement.Rejected(LiveVerificationFailure.CURRENT_STATE_UNAVAILABLE)
}

package io.github.amichne.kast.change.verify

import io.github.amichne.kast.change.contract.LiveAddDeclarationChangePlan
import io.github.amichne.kast.change.contract.LiveReplaceBodyChangePlan
import io.github.amichne.kast.diagnostic.contract.DiagnosticOperations
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash

/** Verification is a fresh read, independent of the writer that produced the expected postimage. */
fun interface LiveAddDeclarationVerifier {
    suspend fun verify(
        plan: LiveAddDeclarationChangePlan,
        expectedPostimage: WorkspaceSourceContentHash,
        replay: LiveAddDeclarationReplay,
    ): Refinement<CompleteLiveAddDeclarationVerification, LiveVerificationFailure>
}

fun interface LiveReplaceBodyVerifier {
    suspend fun verify(
        plan: LiveReplaceBodyChangePlan,
        expectedPostimage: WorkspaceSourceContentHash,
        diagnostics: DiagnosticOperations,
    ): Refinement<CompleteLiveReplaceBodyVerification, LiveVerificationFailure>
}

package io.github.amichne.kast.change.contract

import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.SourceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash

/** Closed source transformations derived by semantic planning. */
sealed interface SourceTextMutation {

    @ConsistentCopyVisibility
    data class InsertAfterDeclaration
    internal constructor(
        val anchor: ExactDeclarationTextRange,
        val declaration: AddDeclarationSourceText,
    ) : SourceTextMutation

    @ConsistentCopyVisibility
    data class InsertIntoClassBody
    internal constructor(
        val anchor: ExactDeclarationTextRange,
        val declaration: AddDeclarationSourceText,
    ) : SourceTextMutation

    @ConsistentCopyVisibility
    data class ReplaceBody
    internal constructor(
        val range: ExactDeclarationTextRange,
        val expected: ExistingBodySourceText,
        val replacement: ReplaceBodySourceText,
    ) : SourceTextMutation
}

class PlannedMutationWrite
internal constructor(
    val source: SymbolDiscoveryFileIdentity.Workspace,
    val sourceRoot: SourceRoot,
    val preimage: WorkspaceSourceContentHash,
    mutations: List<SourceTextMutation>,
) {
    val mutations: List<SourceTextMutation> = mutations.toList()
}

class PlannedMutationWriteSet private constructor(entries: List<PlannedMutationWrite>) {
    val entries: List<PlannedMutationWrite> = entries.toList()

    companion object {
        internal fun singleton(entry: PlannedMutationWrite): PlannedMutationWriteSet =
            PlannedMutationWriteSet(listOf(entry))
    }
}

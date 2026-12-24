package io.github.amichne.kast.change.contract

import io.github.amichne.kast.symbol.contract.ExactDeclarationTextRange
import io.github.amichne.kast.symbol.contract.SymbolDiscoveryFileIdentity
import io.github.amichne.kast.workspace.contract.SourceRoot
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash

/** Closed source transformations derived by semantic planning. */
sealed interface SourceTextMutation {
    /** Adds one declaration at [offset] of the source and removes no text. */
    sealed interface Insertion : SourceTextMutation {
        val anchor: ExactDeclarationTextRange
        val declaration: AddDeclarationSourceText
        val offset: Int
        val textBefore: String
        val textAfter: String

        val insertedText: String
            get() = textBefore + declaration.value + textAfter

        /** Where the resulting source holds [declaration]. */
        val addedText: AddedTextSpan
            get() =
                AddedTextSpan(
                    startInclusive = offset + textBefore.length,
                    endExclusive = offset + textBefore.length + declaration.value.length,
                )
    }

    @ConsistentCopyVisibility
    data class InsertAfterDeclaration
    internal constructor(
        override val anchor: ExactDeclarationTextRange,
        override val declaration: AddDeclarationSourceText,
    ) : Insertion {
        override val offset: Int
            get() = anchor.endExclusive

        override val textBefore: String
            get() = "\n\n"

        override val textAfter: String
            get() = ""
    }

    /** The insertion is before the last character of the anchor, which must be the closing brace of the body. */
    @ConsistentCopyVisibility
    data class InsertIntoClassBody
    internal constructor(
        override val anchor: ExactDeclarationTextRange,
        override val declaration: AddDeclarationSourceText,
    ) : Insertion {
        override val offset: Int
            get() = anchor.endExclusive - 1

        override val textBefore: String
            get() = "\n    "

        override val textAfter: String
            get() = "\n"
    }

    @ConsistentCopyVisibility
    data class ReplaceBody
    internal constructor(
        val range: ExactDeclarationTextRange,
        val expected: ExistingBodySourceText,
        val replacement: ReplaceBodySourceText,
    ) : SourceTextMutation
}

/** Offsets in the source that an edit wrote, not in the source before the edit. */
data class AddedTextSpan(val startInclusive: Int, val endExclusive: Int)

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

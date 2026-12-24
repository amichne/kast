package io.github.amichne.kast.change.intellij

import io.github.amichne.kast.change.contract.SourceTextMutation

internal fun projectIntellijMutationInput(
    path: String,
    preimage: String,
    postimage: String,
    sourceMutations: List<SourceTextMutation>,
): IntellijMutationInput {
    val mutations = sourceMutations.map { mutation ->
        when (mutation) {
            is SourceTextMutation.InsertAfterDeclaration ->
                IntellijTextMutation(
                    mutation.anchor.endExclusive,
                    mutation.anchor.endExclusive,
                    "\n\n${mutation.declaration.value}",
                )
            is SourceTextMutation.InsertIntoClassBody ->
                IntellijTextMutation(
                    mutation.anchor.endExclusive - 1,
                    mutation.anchor.endExclusive - 1,
                    "\n    ${mutation.declaration.value}\n",
                )
            is SourceTextMutation.ReplaceBody ->
                IntellijTextMutation(
                    mutation.range.startInclusive,
                    mutation.range.endExclusive,
                    mutation.replacement.value,
                )
        }
    }
    return IntellijMutationInput(
        sourcePath = path,
        preimageText = preimage,
        postimageText = postimage,
        mutations = mutations,
    )
}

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
            is SourceTextMutation.Insertion ->
                IntellijTextMutation(mutation.offset, mutation.offset, mutation.insertedText)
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

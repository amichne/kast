package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.SourceTextMutation
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.workspace.contract.WorkspaceSourceContentHash
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.HexFormat

/** Exact derived postimage that preserves the successful mutation and content-hash proof. */
internal class DerivedMutationPostimage
private constructor(
    internal val text: String,
    val content: WorkspaceSourceContentHash,
    mutations: List<SourceTextMutation>,
) {
    val mutations: List<SourceTextMutation> = mutations.toList()

    companion object {
        /**
         * Proof transition: `(ObservedMutationPrecondition, List<SourceTextMutation>) ->
         * Refinement<DerivedMutationPostimage, MutationAdmissionFailure>`.
         *
         * Establishes either a non-overlapping existing-source mutation set whose expected text matches the preimage or
         * one whole-file creation against proven absence, plus the SHA-256 identity of the deterministic postimage.
         * [MutationAdmissionFailure] closes invalid mutation sets and unrepresentable content. Raw source text may
         * enter from [ObservedMutationSource] and leave only through the authority-bound IntelliJ mutation boundary.
         */
        fun derive(
            preimage: ObservedMutationPrecondition,
            mutations: List<SourceTextMutation>,
        ): Refinement<DerivedMutationPostimage, MutationAdmissionFailure> {
            if (mutations.isEmpty()) {
                return Refinement.Rejected(MutationAdmissionFailure.EMPTY_MUTATION_SET)
            }
            return when (preimage) {
                is ObservedMutationSource ->
                    when (val rendered = renderExistingSource(preimage.text, mutations)) {
                        is Refinement.Refined -> fromText(rendered.value, mutations)
                        is Refinement.Rejected -> rendered
                    }
                is ObservedAbsentMutationSource -> deriveCreatedFile(mutations)
            }
        }

        /**
         * Proof transition: `List<SourceTextMutation> -> Refinement< DerivedMutationPostimage,
         * MutationAdmissionFailure>` under an admitted absent source.
         *
         * Establishes exactly one whole-file creation and its SHA-256 postimage identity. [MutationAdmissionFailure]
         * closes mixed, missing, or repeated mutation kinds. Raw source text leaves only through the returned stronger
         * postimage.
         */
        private fun deriveCreatedFile(
            mutations: List<SourceTextMutation>
        ): Refinement<DerivedMutationPostimage, MutationAdmissionFailure> {
            val create =
                mutations.singleOrNull() as? SourceTextMutation.CreateFile
                    ?: return Refinement.Rejected(MutationAdmissionFailure.MUTATION_KIND_MISMATCH)
            return fromText(create.content.value, mutations)
        }

        private fun fromText(
            result: String,
            mutations: List<SourceTextMutation>,
        ): Refinement<DerivedMutationPostimage, MutationAdmissionFailure> {
            val content =
                when (
                    val parsed = WorkspaceSourceContentHash.parse(sha256(result.toByteArray(StandardCharsets.UTF_8)))
                ) {
                    is Refinement.Refined -> parsed.value
                    is Refinement.Rejected ->
                        return Refinement.Rejected(MutationAdmissionFailure.SOURCE_HASH_UNREPRESENTABLE)
                }
            return Refinement.Refined(DerivedMutationPostimage(result, content, mutations))
        }

        private fun sha256(bytes: ByteArray): String =
            HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))
    }
}

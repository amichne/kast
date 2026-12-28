package io.github.amichne.kast.change.apply

import io.github.amichne.kast.change.contract.LiveChangePlan
import io.github.amichne.kast.evidence.contract.MutationRecoveryRecord
import io.github.amichne.kast.evidence.contract.RecoverySourcePath
import io.github.amichne.kast.kernel.Refinement

/** What the file of an edit holds now, compared with the two texts that the edit knows. */
enum class EditContent {
    ORIGINAL,
    EDITED,

    /** Empty, or only the first part of the original or of the new text. The IDE empties a file before it writes it. */
    PARTIAL,

    /** Content that Kast does not have, so nothing may replace it without a decision of the user. */
    UNKNOWN,
}

/** The exact original and new bytes of the one file that an edit changes. */
class EditImages
private constructor(
    val source: RecoverySourcePath,
    private val original: ByteArray,
    private val edited: ByteArray,
) {
    fun contentOf(bytes: ByteArray): EditContent =
        when {
            bytes.contentEquals(original) -> EditContent.ORIGINAL
            bytes.contentEquals(edited) -> EditContent.EDITED
            bytes.isStartOf(original) || bytes.isStartOf(edited) -> EditContent.PARTIAL
            else -> EditContent.UNKNOWN
        }

    /** Raw bytes are released only to an admitted source-recovery adapter. */
    fun originalAtRecoveryBoundary(): ByteArray = original.copyOf()

    companion object {
        /**
         * Derives the new text from the stored original again. Unlike [LiveRecoveryAuthority], this needs no current
         * project model, because a restore compares bytes and never repeats the plan.
         */
        fun derive(
            plan: LiveChangePlan,
            record: MutationRecoveryRecord,
        ): Refinement<EditImages, LiveRecoveryAdmissionFailure> {
            val preimage =
                when (val observed = observePreimage(plan, record)) {
                    is Refinement.Refined -> observed.value
                    is Refinement.Rejected -> return observed
                }
            val postimage =
                when (val derived = DerivedMutationPostimage.derive(preimage, plan.writes.entries.single().mutations)) {
                    is Refinement.Refined -> derived.value
                    is Refinement.Rejected -> return Refinement.Rejected(LiveRecoveryAdmissionFailure.POSTIMAGE_INVALID)
                }
            return Refinement.Refined(
                EditImages(
                    source = record.preparation.plannedWrites.single().source,
                    original = preimage.recoveryPreimage.decodeAtRecoveryBoundary(),
                    edited = postimage.text.toByteArray(Charsets.UTF_8),
                )
            )
        }
    }
}

private fun ByteArray.isStartOf(image: ByteArray): Boolean = size < image.size && indices.all { this[it] == image[it] }

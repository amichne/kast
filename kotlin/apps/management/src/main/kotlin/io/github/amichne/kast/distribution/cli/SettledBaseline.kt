package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.ContainerFailure
import io.github.amichne.kast.distribution.contract.baseline.BaselineJournal
import io.github.amichne.kast.distribution.contract.baseline.BaselineReceipt
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The baseline that a store holds, as far as a new workspace depends on it. */
internal sealed interface SettledBaseline {
    data object None : SettledBaseline

    data class Restored(val receipt: String) : SettledBaseline
}

/**
 * A workspace takes its index only when it is created, so one that is created during a restore would stay cold. Go
 * writes both files: the journal exists from the first change to the last, and each restore writes another receipt.
 */
internal fun settledBaseline(store: Path): Refinement<SettledBaseline, ContainerFailure> = containerFiles {
    val receipt = store.resolve(BaselineReceipt.PATH)
    when {
        Files.exists(store.resolve(BaselineJournal.PATH), NOFOLLOW_LINKS) ->
            Refinement.Rejected(ContainerFailure.BASELINE_INCOMPLETE)
        Files.exists(receipt, NOFOLLOW_LINKS) ->
            Refinement.Refined(SettledBaseline.Restored(Files.readString(receipt)))
        else -> Refinement.Refined(SettledBaseline.None)
    }
}

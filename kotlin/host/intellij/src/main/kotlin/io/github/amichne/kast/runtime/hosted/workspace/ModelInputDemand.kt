package io.github.amichne.kast.runtime.hosted.workspace

import io.github.amichne.kast.protocol.contract.ModelInputRevision

/** Which changes of the Gradle model inputs the imported model must have. */
internal sealed interface ModelInputDemand {
    /** Each change that the Host knows now. */
    data object Latest : ModelInputDemand

    /**
     * The changes that the last successful import has. A build can write an input itself during each import, so a new
     * import would not end that. Each request names its own demand and does not rely on this one.
     */
    data object LastImport : ModelInputDemand

    /**
     * The changes that an earlier answer of the imported model can have. The rest of that answer, or the edit that it
     * planned, exists only in this model. A change before the Host admitted the first read of the model can be newer
     * than the import, such as a file that the build writes itself, but it is not newer than the command that got the
     * answer. A later change makes the answer out of date.
     */
    data object EarlierAnswer : ModelInputDemand

    /** The changes that came before a request, which now repeats after an import. */
    data class Before(val request: ModelInputRevision) : ModelInputDemand
}

/** Whether the imported model has the demanded changes. */
internal sealed interface ModelInputCoverage {
    data object Covered : ModelInputCoverage

    data class ReloadRequired(val needs: ModelInputRevision) : ModelInputCoverage
}

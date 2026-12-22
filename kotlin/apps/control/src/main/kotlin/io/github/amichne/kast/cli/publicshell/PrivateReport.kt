package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement

/**
 * A report that composes several Kast reads for the bundled recipe. Only `kast --internal-entrypoint=query report WORD`
 * reaches it: the public command rejects its namespace, and discovery and help do not list it. The agent command that
 * runs it, such as `kast callers`, owns its published output schema.
 */
internal enum class PrivateReport(val word: String) {
    SITES("sites"),
    AFFECTED("affected"),
    IMPACT("impact"),
    CALLERS("callers");

    fun accepts(flag: PublicCliFlag): Boolean = flag in reportProcessFlags || flag in flags

    private val flags: Set<PublicCliFlag>
        get() =
            when (this) {
                SITES -> sitesFlags
                AFFECTED -> affectedFlags
                IMPACT -> impactFlags
                CALLERS -> callersFlags
            }

    companion object {
        const val NAMESPACE = "report"

        fun of(words: List<String>): PrivateReport? = entries.singleOrNull { words == listOf(NAMESPACE, it.word) }
    }
}

/** A private report has no help document. */
private val reportProcessFlags = processFlags - PublicCliFlag.HELP

internal fun lowerReport(
    report: PrivateReport,
    arguments: LexicalArguments,
): Refinement<PublicCliCommand, PublicCliArgumentFailure> {
    if (!arguments.options.keys.all(report::accepts))
        return Refinement.Rejected(PublicCliArgumentFailure.IRRELEVANT_OPTION)
    val catalog =
        when (val selected = selectedCatalog(arguments)) {
            is Refinement.Rejected -> return selected
            is Refinement.Refined -> selected.value
        }
    if (arguments.values(PublicCliFlag.REF).size > 1)
        return Refinement.Rejected(PublicCliArgumentFailure.DUPLICATE_OPTION)
    val workspace = selectedWorkspace(arguments)
    return when (report) {
        PrivateReport.SITES -> sitesCommand(arguments, catalog, workspace)
        PrivateReport.AFFECTED -> affectedCommand(arguments, catalog, workspace)
        PrivateReport.IMPACT -> impactCommand(arguments, catalog, workspace)
        PrivateReport.CALLERS -> callersCommand(arguments, catalog, workspace)
    }
}

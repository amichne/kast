package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement

/** The line of an occurrence. [column] is absent when Kast placed the line. */
internal data class SitesPlaced(val line: Int, val column: Int?)

/** The line of an occurrence and its text without leading space. */
internal data class SitesPlacedText(val line: Int, val column: Int?, val text: String)

/** Places each occurrence on its line, from the workspace file first and from Kast when the file cannot place it. */
internal class SitesPlacement(
    private val files: SitesFiles,
    private val kastLine: (String) -> Refinement<Int, SitesStop>,
) {
    private val sources = mutableMapOf<String, SitesSourceLines?>()

    fun place(site: SitesOccurrenceDocument): Refinement<SitesPlaced, SitesStop> {
        val placed = lines(site)?.place(site.range.startInclusive)
        if (placed != null) return Refinement.Refined(SitesPlaced(placed.line, placed.column))
        return when (val line = kastLine(site.candidateSelector)) {
            is Refinement.Rejected -> line
            is Refinement.Refined -> Refinement.Refined(SitesPlaced(line.value, column = null))
        }
    }

    /** A listed occurrence must name a candidate, so that its reader can follow it. */
    fun placeWithText(site: SitesOccurrenceDocument): Refinement<SitesPlacedText, SitesStop> {
        if (!site.candidateSelector.startsWith(CANDIDATE_PREFIX)) return refused(SitesRefusalReason.CANDIDATE_MISSING)
        val placed =
            when (val read = place(site)) {
                is Refinement.Rejected -> return read
                is Refinement.Refined -> read.value
            }
        val text = lines(site)?.text(placed.line) ?: return refused(SitesRefusalReason.SOURCE_LINE_UNREADABLE)
        return Refinement.Refined(SitesPlacedText(placed.line, placed.column, text))
    }

    private fun lines(site: SitesOccurrenceDocument): SitesSourceLines? =
        sources.getOrPut(site.file) { files.read(site.file)?.let(SitesSourceLines::of) }
}

private const val CANDIDATE_PREFIX = "candidate:"

package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.RelationReferenceContextDocument

/** The classified occurrences of every page, before the completeness summary joins them. */
internal data class SitesClassified(
    val sites: List<SitesSite>,
    val documentationLinks: Int,
    val importLines: Int,
    val callableReferences: Int,
    val labels: Int,
    val accounted: List<SitesAccountedPosition>,
) {
    fun report(completeness: SitesCompleteness, accounting: SitesAccounting): SitesReport =
        SitesReport(
            completeness,
            sites,
            documentationLinks,
            importLines,
            callableReferences,
            labels,
            accounted.takeIf { accounting == SitesAccounting.REPORTED },
        )
}

/** An occurrence that Kast resolved but that is not a use of the declaration: it only counts. */
private enum class SitesCounted {
    IMPORT,
    LABEL,
    CALLABLE_REFERENCE,
}

/** An occurrence on its line. [column] is absent when Kast placed the line. */
private sealed interface SitesLocated {
    val index: Int
    val file: String
    val line: Int
    val column: Int?

    data class Counted(
        override val index: Int,
        override val file: String,
        override val line: Int,
        override val column: Int?,
        val counted: SitesCounted,
    ) : SitesLocated

    data class Listed(
        override val index: Int,
        override val file: String,
        override val line: Int,
        override val column: Int?,
        val context: RelationReferenceContextDocument,
        val text: String,
    ) : SitesLocated
}

/**
 * Places each occurrence on its line and classifies it. An import, an aliased import or a label only counts, and so
 * does a callable reference unless the request lists it. A line whose text opens a comment is a documentation link.
 * Every other occurrence is a listed site. Sites are ordered by file, line, column and page order.
 */
internal class SitesClassification(
    private val request: SitesRequest,
    private val files: SitesFiles,
    private val kastLine: (String) -> Refinement<Int, SitesStop>,
) {
    private val sources = mutableMapOf<String, SitesSourceLines?>()

    fun classify(rows: List<SitesRowDocument>): Refinement<SitesClassified, SitesStop> {
        val located = mutableListOf<SitesLocated>()
        val counts = SitesCounts()
        for ((index, row) in rows.withIndex()) {
            val counted = counted(row.context)
            // A count needs no line unless the caller accounts for the position.
            if (counted != null && request.accounting == SitesAccounting.OMITTED) {
                counts.add(counted)
                continue
            }
            located +=
                when (val placed = locate(index, row, counted)) {
                    is Refinement.Rejected -> return placed
                    is Refinement.Refined -> placed.value
                }
        }
        return Refinement.Refined(fold(located.sortedWith(sitesOrder), counts))
    }

    private fun counted(context: RelationReferenceContextDocument): SitesCounted? =
        when (context) {
            RelationReferenceContextDocument.IMPORT,
            RelationReferenceContextDocument.ALIASED_IMPORT -> SitesCounted.IMPORT
            RelationReferenceContextDocument.LABEL -> SitesCounted.LABEL
            RelationReferenceContextDocument.CALLABLE_REFERENCE ->
                when (request.callableReferences) {
                    SitesCallableReferences.COUNTED -> SitesCounted.CALLABLE_REFERENCE
                    SitesCallableReferences.LISTED -> null
                }
            RelationReferenceContextDocument.TYPE,
            RelationReferenceContextDocument.CODE,
            RelationReferenceContextDocument.COMPANION,
            RelationReferenceContextDocument.FILE_ANNOTATION -> null
        }

    private fun locate(index: Int, row: SitesRowDocument, counted: SitesCounted?): Refinement<SitesLocated, SitesStop> {
        val site = row.site
        if (counted == null && !site.candidateSelector.startsWith(CANDIDATE_PREFIX))
            return refused(SitesRefusalReason.CANDIDATE_MISSING)
        val lines = sources.getOrPut(site.file) { files.read(site.file)?.let(SitesSourceLines::of) }
        val placed = lines?.place(site.range.startInclusive)
        if (placed != null)
            return Refinement.Refined(
                if (counted != null) SitesLocated.Counted(index, site.file, placed.line, placed.column, counted)
                else SitesLocated.Listed(index, site.file, placed.line, placed.column, row.context, placed.text)
            )
        val line =
            when (val read = kastLine(site.candidateSelector)) {
                is Refinement.Rejected -> return read
                is Refinement.Refined -> read.value
            }
        if (counted != null) return Refinement.Refined(SitesLocated.Counted(index, site.file, line, null, counted))
        val text = lines?.text(line) ?: return refused(SitesRefusalReason.SOURCE_LINE_UNREADABLE)
        return Refinement.Refined(SitesLocated.Listed(index, site.file, line, null, row.context, text))
    }

    private fun fold(located: List<SitesLocated>, counts: SitesCounts): SitesClassified {
        val sites = mutableListOf<SitesSite>()
        val accounted = mutableListOf<SitesAccountedPosition>()
        var documentation = 0
        for (occurrence in located) {
            if (request.accounting == SitesAccounting.REPORTED)
                accounted += SitesAccountedPosition(occurrence.file, occurrence.line, occurrence.column)
            when (occurrence) {
                is SitesLocated.Counted -> counts.add(occurrence.counted)
                is SitesLocated.Listed ->
                    if (documentationPrefixes.any(occurrence.text::startsWith)) documentation++
                    else
                        sites +=
                            SitesSite(
                                occurrence.file,
                                occurrence.line,
                                occurrence.context,
                                occurrence.column,
                                occurrence.text.takeIf { request.lineText == SitesLineText.LISTED },
                            )
            }
        }
        return SitesClassified(sites, documentation, counts.imports, counts.references, counts.labels, accounted)
    }
}

private class SitesCounts {
    var imports = 0
        private set

    var labels = 0
        private set

    var references = 0
        private set

    fun add(counted: SitesCounted) {
        when (counted) {
            SitesCounted.IMPORT -> imports++
            SitesCounted.LABEL -> labels++
            SitesCounted.CALLABLE_REFERENCE -> references++
        }
    }
}

private const val CANDIDATE_PREFIX = "candidate:"

/** A comment line, such as a KDoc link, is documentation rather than a use. */
private val documentationPrefixes = listOf("*", "/*", "//")

/** Files compare by Unicode code point, which is the byte order of their UTF-8 names. */
private val byCodePoint =
    Comparator<String> { left, right ->
        var at = 0
        while (at < left.length && at < right.length) {
            val l = left.codePointAt(at)
            val r = right.codePointAt(at)
            if (l != r) return@Comparator l.compareTo(r)
            at += Character.charCount(l)
        }
        (left.length - at).compareTo(right.length - at)
    }

private val sitesOrder =
    compareBy(byCodePoint, SitesLocated::file)
        .thenBy(SitesLocated::line)
        .thenBy { it.column ?: 0 }
        .thenBy(SitesLocated::index)

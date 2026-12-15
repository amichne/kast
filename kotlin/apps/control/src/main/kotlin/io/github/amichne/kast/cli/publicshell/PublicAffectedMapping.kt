package io.github.amichne.kast.cli.publicshell

/** One declaration of a listed file: its exact reference, kind, UTF-16 range and name. */
internal data class AffectedDeclaration(
    val ref: String,
    val kind: AffectedKind,
    val start: Int,
    val end: Int,
    val name: String,
) {
    val size: Int
        get() = end - start

    fun contains(other: AffectedDeclaration): Boolean = start <= other.start && other.end <= end
}

/** A declaration that holds a changed line, and its first and last line. */
internal data class AffectedMapped(val declaration: AffectedDeclaration, val first: Int, val last: Int)

/** The declarations that a file's changed lines map to, in first-mapped order, and the lines inside none. */
internal data class AffectedMapping(val mapped: List<AffectedMapped>, val unmapped: List<Int>)

/**
 * Maps each changed line of one file to the smallest non-local declaration that holds it, and to each non-local
 * constructor that holds it: a constructor's parameters are part of its signature, so a changed constructor property
 * changes the constructor too. Each declaration is mapped once. A declaration inside a function or property is local,
 * so its lines map to the nearest non-local one around it. An inserted blank line changes no declaration, unless the
 * file holds a raw string or text block that it could sit in. Null when a declaration lies outside the file as Kast
 * numbers it.
 */
internal fun mapAffectedDeclarations(
    declarations: List<AffectedDeclaration>,
    source: SitesSourceLines,
    ranges: List<AffectedRange>,
): AffectedMapping? {
    val candidates =
        declarations
            .filterNot { declaration -> declarations.any { it.encloses(declaration) } }
            .map { declaration -> declaration.placed(source) ?: return null }
    val mapped = linkedSetOf<AffectedMapped>()
    val unmapped = mutableListOf<Int>()
    for (line in ranges.flatMap { range -> range.changedLines(source) }) {
        val holding = candidates.filter { line in it.first..it.last }
        // The first of the smallest wins, as the shell's strict comparison chose.
        val smallest = holding.minByOrNull { it.declaration.size }
        if (smallest == null) unmapped += line else mapped += smallest
        mapped += holding.filter { it.declaration.kind == AffectedKind.CONSTRUCTOR }
    }
    return AffectedMapping(mapped.toList(), unmapped)
}

/** The declaration with its first and last line; null when either lies outside the file. */
private fun AffectedDeclaration.placed(source: SitesSourceLines): AffectedMapped? {
    val first = source.place(start)?.line ?: return null
    val last = source.place(end - 1)?.line ?: return null
    return AffectedMapped(this, first, last)
}

/** Each line of the range that can change a declaration: an inserted blank line changes none outside a raw string. */
private fun AffectedRange.changedLines(source: SitesSourceLines): List<Int> =
    (first..last).filterNot { line -> hunk == AffectedHunk.INSERTED && source.blank(line) && !source.holdsRawString }

/** A function or property encloses each other declaration inside its range, which is then local. */
private fun AffectedDeclaration.encloses(other: AffectedDeclaration): Boolean =
    other !== this &&
        (kind == AffectedKind.FUNCTION || kind == AffectedKind.PROPERTY) &&
        contains(other) &&
        (start != other.start || end != other.end)

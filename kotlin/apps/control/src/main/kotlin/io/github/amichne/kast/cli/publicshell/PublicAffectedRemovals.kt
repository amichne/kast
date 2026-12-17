package io.github.amichne.kast.cli.publicshell

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/**
 * A declaration of the base revision that [file] declares fewer times in the working tree, in the same owner.
 * [remaining] is how many declarations of the same name and kind the file still holds, in any owner.
 */
internal data class AffectedRemoval(val file: String, val declaration: AffectedCensusDeclaration, val remaining: Int)

/** Why the removed declarations of [file] are not proven to be all of them. */
internal sealed interface AffectedCensusReason : AffectedReason {
    val file: String

    /** The hunks do not rebuild the base file from the working tree, or a text is not UTF-8. */
    data class BaseUnreadable(override val file: String) : AffectedCensusReason {
        override val text: String
            get() = "REMOVED_BASE_UNREADABLE:$file"
    }

    /**
     * The census of the working tree file does not name the declarations the compiler lists for it, or the file is
     * deleted and has no listing. The census of its base is then not proven to name every removed declaration.
     */
    data class Unverified(override val file: String) : AffectedCensusReason {
        override val text: String
            get() = "REMOVED_CENSUS_UNVERIFIED:$file"
    }

    /**
     * The census of the base file meets syntax that it does not read at base [line], the first such line. No compiler
     * lists the base, so the census is then not proven to name every removed declaration.
     */
    data class Unread(override val file: String, val line: Int) : AffectedCensusReason {
        override val text: String
            get() = "REMOVED_CENSUS_UNREAD:$file:$line"
    }
}

/** The removed declarations of every file whose hunks remove lines, and why any file's census is not proven. */
internal class AffectedCensusResult(val removals: List<AffectedRemoval>, val reasons: List<AffectedCensusReason>)

/**
 * Reads the declarations that a diff removes. [listed] holds, for each changed file whose declarations the compiler
 * listed, the names it listed, locals included; a census of that file's working tree must name exactly those, or no
 * removal of the file is proven. [scripts] are the Kotlin scripts outside every source root, which are not read. A
 * local declaration is part of the changed declaration that holds it, so it is never a removal.
 */
internal fun affectedRemovals(
    diff: AffectedDiff,
    files: SitesFiles,
    listed: Map<String, Set<String>>,
    scripts: Set<String>,
): AffectedCensusResult {
    val removals = mutableListOf<AffectedRemoval>()
    val reasons = mutableListOf<AffectedCensusReason>()
    val edited = diff.edits.groupBy(AffectedEdit::file).filterValues { edits -> edits.any { it.removed.isNotEmpty() } }
    // No source file can use a declaration of a script that is compiled apart from the sources.
    for ((file, edits) in edited.filterKeys { it !in scripts }) {
        val language = AffectedLanguage.of(file) ?: continue
        val current = if (file in diff.deleted) emptyList() else files.read(file)?.let(::rawLines)
        val baseText = current?.let { affectedBase(it, edits) }?.let(::utf8Text)
        val currentText = current?.let(::utf8Text)
        if (baseText == null || currentText == null) reasons += AffectedCensusReason.BaseUnreadable(file)
        else {
            val census = affectedCensus(currentText, language).declarations
            // The compiler lists local declarations too, but no parameter.
            if (listed[file] != census.map(AffectedCensusDeclaration::name).toSet())
                reasons += AffectedCensusReason.Unverified(file)
            val base = affectedCensus(baseText, language)
            base.unread.firstOrNull()?.let { reasons += AffectedCensusReason.Unread(file, it.line) }
            removals += removed(file, base.declarations, census)
        }
    }
    return AffectedCensusResult(removals, reasons)
}

/**
 * Each owner, name and kind that [before] declares more often than [after], counting only declarations that are not
 * local. The owner is part of the match, so a member that moves to another type of the same file is still a removal
 * from the type that held it. The removal's remaining count is every declaration of its name and kind that the file
 * still holds, whatever its owner: a use of the name can bind to any of them, so the removal stays unproven.
 */
private fun removed(
    file: String,
    before: List<AffectedCensusDeclaration>,
    after: List<AffectedCensusDeclaration>,
): List<AffectedRemoval> {
    val members = after.filterNot(AffectedCensusDeclaration::local)
    val owned = members.groupingBy { Triple(it.owner, it.name, it.kind) }.eachCount()
    val named = members.groupingBy { it.name to it.kind }.eachCount()
    return before
        .filterNot(AffectedCensusDeclaration::local)
        .groupBy { Triple(it.owner, it.name, it.kind) }
        .mapNotNull { (key, declarations) ->
            if (declarations.size <= (owned[key] ?: 0)) return@mapNotNull null
            val traits = declarations.flatMapTo(mutableSetOf(), AffectedCensusDeclaration::traits)
            // A removal is an unnamed companion only when no removed declaration of its name is a named type.
            val unnamed = declarations.all(AffectedCensusDeclaration::unnamedCompanion)
            val left = named[key.second to key.third] ?: 0
            AffectedRemoval(file, declarations.first().copy(traits = traits, unnamedCompanion = unnamed), left)
        }
}

/**
 * The base file, rebuilt from the working tree lines and the `-U0` hunks in diff order. Null when a hunk's added lines
 * are not the working tree lines at its position, so the hunks do not describe this working tree.
 */
internal fun affectedBase(current: List<String>, edits: List<AffectedEdit>): List<String>? {
    val base = mutableListOf<String>()
    var next = 0
    for (edit in edits) {
        // A hunk that adds no line follows line newStart; any other hunk starts at it.
        val start = if (edit.added.isEmpty()) edit.newStart else edit.newStart - 1
        if (start < next || start + edit.added.size > current.size) return null
        base += current.subList(next, start)
        if (current.subList(start, start + edit.added.size) != edit.added) return null
        base += edit.removed
        next = start + edit.added.size
    }
    base += current.subList(next, current.size)
    return base
}

/** The lines of a file, one character per byte, without their newlines; a final newline ends the last line. */
internal fun rawLines(bytes: ByteArray): List<String> {
    val text = String(bytes, Charsets.ISO_8859_1)
    if (text.isEmpty()) return emptyList()
    val lines = text.split('\n')
    return if (text.endsWith('\n')) lines.dropLast(1) else lines
}

/** The lines as UTF-8 text, or null when their bytes are not UTF-8. */
private fun utf8Text(lines: List<String>): String? =
    strictUtf8(lines.joinToString("\n").toByteArray(Charsets.ISO_8859_1))

/**
 * A file as Kast numbers its document: without a leading byte order mark and with each CRLF one newline. Null for bytes
 * that are not UTF-8 or a carriage return outside a CRLF, which Kast may number differently.
 */
internal fun kastText(bytes: ByteArray): String? {
    val text = strictUtf8(bytes)?.removePrefix("\uFEFF")?.replace("\r\n", "\n") ?: return null
    return text.takeUnless { '\r' in it }
}

private fun strictUtf8(bytes: ByteArray): String? =
    try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

/**
 * The names a use of a declaration can spell: its own name, and the accessor names of a property through which the
 * other language calls it. Java calls a Kotlin property `x` as `getX` and `setX`, and `isX` as `isX` and `setX`; Kotlin
 * calls a Java method `getX`, `setX` or `isX` as the property `x` or `isX`.
 */
internal fun affectedSpellings(name: String, kind: AffectedKind, language: AffectedLanguage): Set<String> {
    val spellings = mutableSetOf(name)
    when {
        kind == AffectedKind.PROPERTY && language == AffectedLanguage.KOTLIN ->
            if (accessor(name, "is")) spellings += "set" + name.drop(2)
            else {
                val capitalized = name.replaceFirstChar(Char::uppercaseChar)
                spellings += "get$capitalized"
                spellings += "set$capitalized"
            }
        kind == AffectedKind.FUNCTION && language == AffectedLanguage.JAVA ->
            when {
                accessor(name, "is") -> Unit
                accessor(name, "get") || accessor(name, "set") -> spellings += propertyName(name.drop(ACCESSOR.length))
            }
    }
    return spellings
}

/** `get` and `set` have the same length. */
private const val ACCESSOR = "get"

private fun accessor(name: String, prefix: String): Boolean =
    name.length > prefix.length && name.startsWith(prefix) && name[prefix.length].isUpperCase()

/** Kotlin's property name for a Java accessor: `URL` becomes `url`, and `URLText` becomes `urlText`. */
private fun propertyName(rest: String): String {
    val upper = rest.takeWhile(Char::isUpperCase).length
    val lowered = if (upper > 1 && upper < rest.length) upper - 1 else upper
    return rest.take(lowered).lowercase() + rest.drop(lowered)
}

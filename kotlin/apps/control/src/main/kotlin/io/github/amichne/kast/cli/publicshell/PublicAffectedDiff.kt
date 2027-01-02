package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** What one git run gave: its status and standard output, or why it gave neither. */
internal sealed interface AffectedGitRun {
    class Exited(val status: Int, val output: ByteArray) : AffectedGitRun

    /** git did not start. */
    data object Unavailable : AffectedGitRun

    /** git printed more than the limit; its output is not read. */
    data object OverLimit : AffectedGitRun
}

/** git in the workspace root, one run of these arguments at a time. */
internal fun interface AffectedGit {
    fun run(arguments: List<String>): AffectedGitRun
}

/** A changed hunk inserts only new lines, or changes or removes old ones. */
internal enum class AffectedHunk {
    INSERTED,
    CHANGED,
}

/** Lines [first] to [last] of [file] in the working tree that the diff changes. A deletion is the line before it. */
internal data class AffectedRange(val file: String, val first: Int, val last: Int, val hunk: AffectedHunk) {
    fun holds(file: String, line: Int): Boolean = this.file == file && line in first..last
}

/**
 * One hunk of [file] as git printed it: its [removed] and [added] lines, each without its mark and its newline, in the
 * bytes git printed, one character per byte. [newStart] is the hunk's first line in the working tree; a hunk that adds
 * no line follows line [newStart]. A deleted file has one hunk of every line it held, at line 0.
 */
internal data class AffectedEdit(
    val file: String,
    val newStart: Int,
    val removed: List<String>,
    val added: List<String>,
)

/**
 * The changed ranges of every source file that still exists, in diff order, each deleted source file, and every hunk
 * with its lines.
 */
internal data class AffectedDiff(
    val ranges: List<AffectedRange>,
    val deleted: List<String>,
    val edits: List<AffectedEdit> = emptyList(),
)

/**
 * The changes against one base commit: the diff and the untracked source files, also those in a submodule that git can
 * compare, and the submodules.
 */
internal data class AffectedChanges(
    val diff: AffectedDiff,
    val untracked: List<String>,
    val submodules: AffectedSubmodules,
)

internal val sourcePatterns = listOf("--", "*.kt", "*.kts", "*.java")

/**
 * Asks git for the changes against [base]. The base resolves to one commit first, so the diff reads no other argument
 * as a revision. Each run reads the caller's configuration; the flags fix every option that would change the printed
 * form: prefixes, quoting, color, renames, external diff and text conversion.
 */
internal fun affectedChanges(git: AffectedGit, base: String): Refinement<AffectedChanges, AffectedRefusalReason> {
    if (base.isEmpty() || base.startsWith("-")) return Refinement.Rejected(AffectedRefusalReason.BASE_UNRESOLVED)
    val revision = listOf("rev-parse", "--verify", "--quiet", "$base^{commit}")
    val commit =
        when (val read = git.run(revision).read(AffectedRefusalReason.BASE_UNRESOLVED, ::commitName)) {
            is Refinement.Rejected -> return read
            is Refinement.Refined -> read.value
        }
    val diff =
        when (
            val read = git.run(diffArguments(commit)).read(AffectedRefusalReason.DIFF_UNREADABLE, ::parseAffectedDiff)
        ) {
            is Refinement.Rejected -> return read
            is Refinement.Refined -> read.value
        }
    val untracked =
        when (val read = git.run(untrackedArguments).read(AffectedRefusalReason.UNTRACKED_UNREADABLE, ::nulSeparated)) {
            is Refinement.Rejected -> return read
            is Refinement.Refined -> read.value
        }
    return when (val read = affectedSubmodules(git, commit)) {
        is Refinement.Rejected -> read
        is Refinement.Refined -> {
            val source = SourceChanges(diff, untracked) + read.value.source
            Refinement.Refined(AffectedChanges(source.diff, source.untracked, read.value))
        }
    }
}

/** The output of a run that exited 0, read by [parse]; any other run is [unreadable], or git is unavailable. */
internal fun <Value> AffectedGitRun.read(
    unreadable: AffectedRefusalReason,
    parse: (ByteArray) -> Refinement<Value, AffectedRefusalReason>,
): Refinement<Value, AffectedRefusalReason> =
    when (this) {
        AffectedGitRun.Unavailable -> Refinement.Rejected(AffectedRefusalReason.GIT_UNAVAILABLE)
        AffectedGitRun.OverLimit -> Refinement.Rejected(unreadable)
        is AffectedGitRun.Exited -> if (status == 0) parse(output) else Refinement.Rejected(unreadable)
    }

private fun commitName(output: ByteArray): Refinement<String, AffectedRefusalReason> =
    output.decodeToString().trimEnd('\n').takeIf(objectName::matches)?.let { Refinement.Refined(it) }
        ?: Refinement.Rejected(AffectedRefusalReason.BASE_UNRESOLVED)

private val objectName = Regex("[0-9a-f]{40}|[0-9a-f]{64}")

internal fun diffArguments(commit: String): List<String> =
    listOf(
        "-c",
        "core.quotePath=false",
        "diff",
        "--no-ext-diff",
        "--no-textconv",
        "--no-color",
        "--no-renames",
        "--relative",
        "--src-prefix=a/",
        "--dst-prefix=b/",
        "-U0",
        commit,
    ) + sourcePatterns

internal val untrackedArguments: List<String> =
    listOf("-c", "core.quotePath=false", "ls-files", "-z", "--others", "--exclude-standard") + sourcePatterns

/** Names that git ends each with a NUL; a name that is not UTF-8 or a name without its NUL is not representable. */
internal fun nulSeparated(output: ByteArray): Refinement<List<String>, AffectedRefusalReason> {
    if (output.isNotEmpty() && output.last() != NUL)
        return Refinement.Rejected(AffectedRefusalReason.PATH_NOT_REPRESENTABLE)
    val names = mutableListOf<String>()
    var start = 0
    for (index in output.indices) {
        if (output[index] == NUL) {
            names +=
                utf8(output.copyOfRange(start, index))
                    ?: return Refinement.Rejected(AffectedRefusalReason.PATH_NOT_REPRESENTABLE)
            start = index + 1
        }
    }
    return Refinement.Refined(names)
}

private const val NUL: Byte = 0

private fun utf8(bytes: ByteArray): String? =
    try {
        Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes))
            .toString()
    } catch (_: CharacterCodingException) {
        null
    }

private val hunkHeader = Regex("""^@@ -(\d+)(?:,(\d+))? \+(\d+)(?:,(\d+))? @@""")

/**
 * Reads a `-U0` diff. Each hunk header gives how many removed and added lines follow, so a removed line that starts
 * with `-- ` is not a file header. Only file names are decoded as UTF-8: a changed line may use any encoding.
 */
internal fun parseAffectedDiff(output: ByteArray): Refinement<AffectedDiff, AffectedRefusalReason> {
    val parser = AffectedDiffParser()
    var start = 0
    for (index in 0..output.size) {
        val end = index == output.size
        if (!end && output[index] != '\n'.code.toByte()) continue
        // A final newline ends the last line; no empty line follows it.
        if (!end || start < index)
            parser.line(output.copyOfRange(start, index))?.let {
                return Refinement.Rejected(it)
            }
        start = index + 1
    }
    return parser.finish()
}

private class AffectedDiffParser {
    private val ranges = mutableListOf<AffectedRange>()
    private val deleted = mutableListOf<String>()
    private val edits = mutableListOf<AffectedEdit>()
    private var removedLines = mutableListOf<String>()
    private var addedLines = mutableListOf<String>()
    private var old: String? = null
    private var current: String? = null
    private var named = false
    private var removed = 0
    private var added = 0

    /** Reads one line without its newline; a failure stops the parse. */
    fun line(bytes: ByteArray): AffectedRefusalReason? {
        // Each byte is one character here, so a header keeps its exact bytes until its name is decoded.
        val text = String(bytes, Charsets.ISO_8859_1)
        if (removed > 0 || added > 0) return body(text)
        return when {
            text.startsWith("\\") -> null
            text.startsWith("diff --git ") -> {
                old = null
                current = null
                named = false
                null
            }
            text.startsWith("--- ") -> source(text.removePrefix("--- "))
            text.startsWith("+++ ") -> target(text.removePrefix("+++ "))
            text.startsWith("@@ ") -> hunk(text)
            else -> null
        }
    }

    fun finish(): Refinement<AffectedDiff, AffectedRefusalReason> =
        if (removed > 0 || added > 0) Refinement.Rejected(AffectedRefusalReason.DIFF_UNREADABLE)
        else Refinement.Refined(AffectedDiff(ranges, deleted, edits))

    private fun body(text: String): AffectedRefusalReason? {
        when {
            text.startsWith("\\") -> Unit
            text.startsWith("-") && removed > 0 -> {
                removed--
                removedLines += text.substring(1)
            }
            text.startsWith("+") && added > 0 -> {
                added--
                addedLines += text.substring(1)
            }
            else -> return AffectedRefusalReason.DIFF_UNREADABLE
        }
        return null
    }

    private fun target(raw: String): AffectedRefusalReason? {
        named = true
        if (raw == DEV_NULL) {
            deleted += old ?: return AffectedRefusalReason.DIFF_UNREADABLE
            current = null
            return null
        }
        return when (val decoded = decodeName(raw, "b/")) {
            is Refinement.Rejected -> decoded.failure
            is Refinement.Refined -> {
                current = decoded.value
                null
            }
        }
    }

    private fun hunk(text: String): AffectedRefusalReason? {
        val match = hunkHeader.find(text) ?: return AffectedRefusalReason.DIFF_UNREADABLE
        if (!named) return AffectedRefusalReason.DIFF_UNREADABLE
        val groups = match.groupValues
        removed = groups[OLD_COUNT].toIntOrNull() ?: 1
        added = groups[NEW_COUNT].toIntOrNull() ?: 1
        val first = groups[NEW_START].toInt()
        removedLines = mutableListOf()
        addedLines = mutableListOf()
        val edited = current ?: old ?: return AffectedRefusalReason.DIFF_UNREADABLE
        edits += AffectedEdit(edited, first, removedLines, addedLines)
        val file = current ?: return null
        val range =
            if (added == 0) maxOf(first, 1).let { AffectedRange(file, it, it, hunkOf(removed)) }
            else AffectedRange(file, first, first + added - 1, hunkOf(removed))
        ranges += range
        return null
    }

    private fun hunkOf(removed: Int) = if (removed == 0) AffectedHunk.INSERTED else AffectedHunk.CHANGED

    /** The old name of the next file; a created file has none. */
    private fun source(raw: String): AffectedRefusalReason? {
        if (raw == DEV_NULL) {
            old = null
            return null
        }
        return when (val decoded = decodeName(raw, "a/")) {
            is Refinement.Rejected -> decoded.failure
            is Refinement.Refined -> {
                old = decoded.value
                null
            }
        }
    }
}

private const val DEV_NULL = "/dev/null"
private const val OLD_COUNT = 2
private const val NEW_START = 3
private const val NEW_COUNT = 4

/** git ends a name that holds a space with a tab, and quotes a name it cannot print plainly. */
private fun decodeName(raw: String, prefix: String): Refinement<String, AffectedRefusalReason> {
    val name = raw.removeSuffix("\t")
    if (name.startsWith("\"")) return Refinement.Rejected(AffectedRefusalReason.PATH_NOT_REPRESENTABLE)
    if (!name.startsWith(prefix)) return Refinement.Rejected(AffectedRefusalReason.DIFF_UNREADABLE)
    val decoded =
        utf8(name.removePrefix(prefix).toByteArray(Charsets.ISO_8859_1))
            ?: return Refinement.Rejected(AffectedRefusalReason.PATH_NOT_REPRESENTABLE)
    return Refinement.Refined(decoded)
}

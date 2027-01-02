package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement

/** The path of a submodule below the workspace root, relative to it. */
@JvmInline
internal value class SubmodulePath private constructor(val value: String) {
    /**
     * The options that run git in this submodule. Without its own Git data, as when it is not checked out, git fails:
     * it does not take the repository around it.
     */
    val inside: List<String>
        get() = listOf("-C", value, "--git-dir=.git")

    /** The path from the workspace root of a [file] of this submodule. */
    fun file(file: String): String = "$value/$file"

    /** This path from the workspace root, when it is relative to the submodule at [outer]. */
    fun within(outer: SubmodulePath): SubmodulePath = SubmodulePath(outer.file(value))

    companion object {
        /** Whether git runs with [arguments] in a submodule. Every other run is in the workspace root. */
        fun isInside(arguments: List<String>): Boolean = arguments.firstOrNull() == "-C"

        /** The submodule of one index entry of `git ls-files --stage`, or null when the entry is no submodule. */
        fun staged(entry: String): StagedSubmodule? =
            entry
                .takeIf { it.startsWith("$GITLINK ") }
                ?.let { StagedSubmodule(SubmodulePath(it.substringAfter('\t')), it.split(' ', limit = 3)[1]) }

        /** The path of a changed [entry], or null when it is a submodule on neither side. */
        fun changed(entry: ChangedEntry): SubmodulePath? =
            entry.path.takeIf { GITLINK in entry.modes }?.let(::SubmodulePath)
    }
}

/** A submodule of one index, and the [commit] that the index holds for it. */
internal data class StagedSubmodule(val path: SubmodulePath, val commit: String)

/** One submodule of the index, and whether git also listed the submodules that it holds. */
internal data class HeldSubmodule(val path: SubmodulePath, val index: SubmoduleIndex)

internal enum class SubmoduleIndex {
    READ,
    UNREAD,
}

/**
 * The submodules below the workspace root. No other git run of this command reads inside one: the diff drops its entry,
 * the untracked listing stops at its directory, and the text search leaves it out.
 */
internal data class AffectedSubmodules(
    /** Each one that the index holds, also inside another one, so a use of a removed declaration can lie in it. */
    val held: List<HeldSubmodule>,
    /** Each one whose source can differ from the base, or that only one of the two has. */
    val changed: List<SubmodulePath>,
)

/** Asks git for the submodules of the index and for those whose source differs from [commit]. */
internal fun affectedSubmodules(
    git: AffectedGit,
    commit: String,
): Refinement<AffectedSubmodules, AffectedRefusalReason> {
    val top = AffectedCheckout(git, emptyList()) { it }
    val staged =
        when (val read = top.staged()) {
            is Refinement.Rejected -> return read
            is Refinement.Refined -> read.value
        }
    return when (val read = top.changed(commit)) {
        is Refinement.Rejected -> read
        is Refinement.Refined -> Refinement.Refined(top.submodules(staged, read.value))
    }
}

/**
 * One repository of the workspace: its own, or a submodule that git reads with [options]. [locate] gives the path of
 * its submodules below the workspace root. Each submodule answers for itself, because a repository reports a change
 * below a submodule only when the configuration of that submodule lets it: `submodule.NAME.ignore`,
 * `diff.ignoreSubmodules` and `status.showUntrackedFiles` can each hide one.
 */
private class AffectedCheckout(
    private val git: AffectedGit,
    private val options: List<String>,
    private val locate: (SubmodulePath) -> SubmodulePath,
) {
    fun staged(): Refinement<List<StagedSubmodule>, AffectedRefusalReason> =
        git.run(options + stagedArguments).read(SUBMODULE_UNREAD, ::stagedSubmodules)

    fun changed(base: String): Refinement<List<ChangedEntry>, AffectedRefusalReason> =
        git.run(options + changedEntryArguments(base)).read(SUBMODULE_UNREAD, ::changedEntries)

    /** The [staged] submodules and each one below them. [entries] are the changes of this repository. */
    fun submodules(staged: List<StagedSubmodule>, entries: List<ChangedEntry>): AffectedSubmodules {
        val moved = entries.mapNotNull { entry -> SubmodulePath.changed(entry)?.let { it to entry } }.toMap()
        val found = staged.map { submodule(it, moved[it.path]) }
        val gone = moved.keys - staged.map(StagedSubmodule::path).toSet()
        return AffectedSubmodules(
            held = found.flatMap(AffectedSubmodules::held),
            changed = (found.flatMap(AffectedSubmodules::changed) + gone.map(locate)).sortedBy(SubmodulePath::value),
        )
    }

    /** What [submodule] holds. [moved] is its change between the base and the commit that it has checked out. */
    private fun submodule(submodule: StagedSubmodule, moved: ChangedEntry?): AffectedSubmodules {
        val path = locate(submodule.path)
        val inside = AffectedCheckout(git, path.inside) { it.within(path) }
        return when (val staged = inside.staged()) {
            is Refinement.Rejected ->
                AffectedSubmodules(
                    listOf(HeldSubmodule(path, SubmoduleIndex.UNREAD)),
                    listOf(path).filterNot { moved == null && holdsNoSource(path) },
                )
            is Refinement.Refined -> {
                // Without the submodule on both sides, no base exists: its source is new.
                val both = moved?.takeIf { entry -> entry.modes.all { it == GITLINK } }
                val entries = inside.changed(both?.base ?: submodule.commit)
                val keeps = (moved == null || both != null) && inside.keepsSource(entries)
                val inner = inside.submodules(staged.value, entries.orEmpty())
                AffectedSubmodules(
                    listOf(HeldSubmodule(path, SubmoduleIndex.READ)) + inner.held,
                    listOf(path).filterNot { keeps } + inner.changed,
                )
            }
        }
    }

    /**
     * Whether the directory of the submodule at [path], which has no Git data of its own, holds no source, as git
     * leaves it without a checkout. The repository around it then answers, and exits 1. Git fails when the Git data is
     * there and leads nowhere, such as to a path of another machine.
     */
    private fun holdsNoSource(path: SubmodulePath): Boolean =
        when (val run = git.run(sourceArguments(path))) {
            AffectedGitRun.Unavailable,
            AffectedGitRun.OverLimit -> false
            is AffectedGitRun.Exited -> run.status == 1
        }

    /** Whether only other files, such as resources, differ. The submodules below this one answer for themselves. */
    private fun keepsSource(entries: Refinement<List<ChangedEntry>, AffectedRefusalReason>): Boolean =
        entries is Refinement.Refined &&
            entries.value.none { AffectedLanguage.of(it.path) != null } &&
            git.run(options + untrackedArguments).proves(::nulSeparated) { it.isEmpty() }
}

/** Without its changes, a repository has an unknown source, and its submodules are compared with its index. */
private fun Refinement<List<ChangedEntry>, AffectedRefusalReason>.orEmpty(): List<ChangedEntry> =
    when (this) {
        is Refinement.Rejected -> emptyList()
        is Refinement.Refined -> value
    }

private fun stagedSubmodules(output: ByteArray): Refinement<List<StagedSubmodule>, AffectedRefusalReason> =
    when (val read = nulSeparated(output)) {
        is Refinement.Rejected -> read
        is Refinement.Refined ->
            Refinement.Refined(read.value.mapNotNull(SubmodulePath::staged).distinctBy(StagedSubmodule::path))
    }

/** Whether git answered and [proof] holds for the output that [parse] reads. */
private fun <Value> AffectedGitRun.proves(
    parse: (ByteArray) -> Refinement<Value, AffectedRefusalReason>,
    proof: (Value) -> Boolean,
): Boolean =
    when (val read = read(SUBMODULE_UNREAD, parse)) {
        is Refinement.Rejected -> false
        is Refinement.Refined -> proof(read.value)
    }

private val SUBMODULE_UNREAD = AffectedRefusalReason.SUBMODULES_UNREADABLE

internal val stagedArguments: List<String> = listOf("ls-files", "-z", "--stage")

/** One entry of `git diff --raw`: the modes of both sides, the object that the base holds, and the path. */
internal data class ChangedEntry(val modes: List<String>, val base: String, val path: String)

/** Without renames, git prints each entry as `:MODE MODE OBJECT OBJECT STATUS` and then one path. */
private fun changedEntries(output: ByteArray): Refinement<List<ChangedEntry>, AffectedRefusalReason> =
    when (val read = nulSeparated(output)) {
        is Refinement.Rejected -> read
        is Refinement.Refined -> {
            val entries = read.value.chunked(2).map { it.first().removePrefix(":").split(' ') to it.drop(1) }
            if (entries.any { (fields, path) -> fields.size != RAW_FIELDS || path.isEmpty() })
                Refinement.Rejected(AffectedRefusalReason.SUBMODULES_UNREADABLE)
            else
                Refinement.Refined(
                    entries.map { (fields, path) -> ChangedEntry(fields.take(2), fields[2], path.single()) }
                )
        }
    }

/** The changes since [commit]. Of a submodule, only another commit counts, whatever the configuration hides. */
internal fun changedEntryArguments(commit: String): List<String> =
    listOf("diff", "--raw", "--no-abbrev", "-z", "--no-ext-diff", "--no-renames", "--relative") +
        listOf("--ignore-submodules=dirty", commit)

/** Lists the source files in the directory of the submodule at [path], and exits 1 when it holds none. */
internal fun sourceArguments(path: SubmodulePath): List<String> =
    listOf("-C", path.value, "grep", "-l", "-z", "--untracked", "--no-color", "-e", "") + sourcePatterns

/** The mode that git gives a submodule, both in the index and in a tree. */
private const val GITLINK = "160000"
private const val RAW_FIELDS = 5

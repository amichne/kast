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
        /** The path of one index entry of `git ls-files --stage`, or null when the entry is no submodule. */
        fun staged(entry: String): SubmodulePath? =
            entry.takeIf { it.startsWith("$GITLINK ") }?.let { SubmodulePath(it.substringAfter('\t')) }

        /** The path of a changed [entry], or null when it is a submodule on neither side. */
        fun changed(entry: ChangedEntry): SubmodulePath? =
            entry.path.takeIf { GITLINK in entry.modes }?.let(::SubmodulePath)
    }
}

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
    val unreadable = AffectedRefusalReason.SUBMODULES_UNREADABLE
    val held =
        when (val read = git.run(stagedArguments).read(unreadable, ::nulSeparated)) {
            is Refinement.Rejected -> return read
            is Refinement.Refined -> staged(read.value).flatMap { held(git, it) }
        }
    return when (val read = git.run(changedEntryArguments(commit)).read(unreadable, ::changedEntries)) {
        is Refinement.Rejected -> read
        is Refinement.Refined -> {
            val changed =
                read.value.mapNotNull { entry ->
                    SubmodulePath.changed(entry)?.takeUnless { keepsSource(git, it, entry) }
                }
            Refinement.Refined(AffectedSubmodules(held, changed))
        }
    }
}

private fun staged(entries: List<String>): List<SubmodulePath> = entries.mapNotNull(SubmodulePath::staged).distinct()

/** The submodule at [path] and then each one inside it. */
private fun held(git: AffectedGit, path: SubmodulePath): List<HeldSubmodule> =
    when (val read = git.run(path.inside + stagedArguments).read(SUBMODULE_UNREAD, ::nulSeparated)) {
        is Refinement.Rejected -> listOf(HeldSubmodule(path, SubmoduleIndex.UNREAD))
        is Refinement.Refined ->
            listOf(HeldSubmodule(path, SubmoduleIndex.READ)) + staged(read.value).flatMap { held(git, it.within(path)) }
    }

/**
 * Whether git proves that the source at [path] is that of the base of [entry]: only other files, such as resources,
 * differ. A submodule that only one side has adds or removes its source, and one inside it that differs can hold
 * source.
 */
private fun keepsSource(git: AffectedGit, path: SubmodulePath, entry: ChangedEntry): Boolean =
    entry.modes.all { it == GITLINK } &&
        git.run(path.inside + changedEntryArguments(entry.base)).proves(::changedEntries) { changed ->
            changed.none { AffectedLanguage.of(it.path) != null || SubmodulePath.changed(it) != null }
        } &&
        git.run(path.inside + untrackedArguments).proves(::nulSeparated) { it.isEmpty() }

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

/** The option overrides each `submodule.NAME.ignore` setting, which can hide a change from the caller's own diff. */
internal fun changedEntryArguments(commit: String): List<String> =
    listOf("diff", "--raw", "--no-abbrev", "-z", "--no-ext-diff", "--no-renames", "--relative") +
        listOf("--ignore-submodules=none", commit)

/** The mode that git gives a submodule, both in the index and in a tree. */
private const val GITLINK = "160000"
private const val RAW_FIELDS = 5

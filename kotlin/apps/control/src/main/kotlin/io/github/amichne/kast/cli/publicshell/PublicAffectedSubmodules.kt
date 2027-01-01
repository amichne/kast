package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement

/** The path of a submodule below the workspace root, relative to it. */
@JvmInline
internal value class SubmodulePath private constructor(val value: String) {
    /** Whether a file can lie both in this submodule and below [directory], a plain path relative to the same root. */
    fun meets(directory: String): Boolean =
        value == directory || value.startsWith("$directory/") || directory.startsWith("$value/")

    companion object {
        /** The path of one index entry of `git ls-files --stage`, or null when the entry is no submodule. */
        fun staged(entry: String): SubmodulePath? =
            entry.takeIf { it.startsWith("$GITLINK ") }?.let { SubmodulePath(it.substringAfter('\t')) }

        /** The [path] of one `git diff --raw` [entry], or null when the entry is a submodule on neither side. */
        fun changed(entry: String, path: String): SubmodulePath? =
            path
                .takeIf { entry.split(' ').take(RAW_MODES).any { mode -> mode.removePrefix(":") == GITLINK } }
                ?.let(::SubmodulePath)
    }
}

/**
 * The submodules below the workspace root. No other git run of this command reads inside one: the diff drops its entry,
 * the untracked listing stops at its directory, and the text search leaves it out.
 */
internal data class AffectedSubmodules(
    /** Each one that the index holds, so a use of a removed declaration can lie in it. */
    val held: List<SubmodulePath>,
    /** Each one whose commit or content differs from the base, or that only one of the two has. */
    val changed: List<SubmodulePath>,
)

/** Asks git for the submodules of the index and for those that differ from [commit]. */
internal fun affectedSubmodules(
    git: AffectedGit,
    commit: String,
): Refinement<AffectedSubmodules, AffectedRefusalReason> {
    val unreadable = AffectedRefusalReason.SUBMODULES_UNREADABLE
    val held =
        when (val read = git.run(stagedArguments).read(unreadable, ::nulSeparated)) {
            is Refinement.Rejected -> return read
            is Refinement.Refined -> read.value.mapNotNull(SubmodulePath::staged).distinct()
        }
    return when (val read = git.run(changedEntryArguments(commit)).read(unreadable, ::nulSeparated)) {
        is Refinement.Rejected -> read
        is Refinement.Refined -> {
            // Without renames, git prints each entry as its modes and then one path.
            val entries = read.value.chunked(RAW_FIELDS)
            if (entries.any { it.size != RAW_FIELDS }) Refinement.Rejected(unreadable)
            else
                Refinement.Refined(
                    AffectedSubmodules(held, entries.mapNotNull { (entry, path) -> SubmodulePath.changed(entry, path) })
                )
        }
    }
}

internal val stagedArguments: List<String> = listOf("ls-files", "-z", "--stage")

/** The option overrides each `submodule.NAME.ignore` setting, which can hide a change from the caller's own diff. */
internal fun changedEntryArguments(commit: String): List<String> =
    listOf("diff", "--raw", "-z", "--no-ext-diff", "--no-renames", "--relative", "--ignore-submodules=none", commit)

/** The mode that git gives a submodule, both in the index and in a tree. */
private const val GITLINK = "160000"
private const val RAW_MODES = 2
private const val RAW_FIELDS = 2

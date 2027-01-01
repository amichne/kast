package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement

/** The [files] that can hold a use of a removed declaration, and the [names] that spell it there. */
internal class AffectedSpelled(
    val names: Set<String>,
    val files: Refinement<List<String>, AffectedRemovedReason>,
    /** Why a file outside [files] can spell one of the names. */
    val unsearched: List<AffectedRemovedReason>,
)

/** Where the text search for removed names looks: the directory of [domain], also in each of [submodules]. */
internal class AffectedRemovedScope(private val domain: CliSourceDomain?, private val submodules: List<HeldSubmodule>) {
    /** Null when the directory cannot be a pathspec. */
    private val patterns: List<String>? = removedPatterns(domain)

    /** Why the search does not prove each use of [name]. */
    fun unproven(name: String): List<AffectedRemovedReason> =
        listOfNotNull(
            AffectedRemovedReason.DomainUnapplied(name).takeIf {
                patterns == null || domain?.beyondDirectory() == true
            }
        )

    /** The files that spell any of [spellings] of the declaration [name] as a word. */
    fun spelled(git: AffectedGit, name: String, spellings: Set<String>): AffectedSpelled {
        val own =
            when (val search = search(git, spellingArguments(spellings, patterns ?: sourcePatterns))) {
                SpellingSearch.Failed ->
                    return AffectedSpelled(
                        spellings,
                        Refinement.Rejected(AffectedRemovedReason.TextSearchFailed(name)),
                        emptyList(),
                    )
                is SpellingSearch.Listed -> search.files
            }
        val inside = submodules.map { search(git, it, spellings) }
        return AffectedSpelled(
            spellings,
            Refinement.Refined(own + inside.filterIsInstance<SpellingSearch.Listed>().flatMap { it.files }),
            listOfNotNull(AffectedRemovedReason.SubmodulesUnsearched(name).takeIf { SpellingSearch.Failed in inside }),
        )
    }

    private fun search(git: AffectedGit, submodule: HeldSubmodule, spellings: Set<String>): SpellingSearch {
        val path = submodule.path
        val patterns = patternsIn(path) ?: return SpellingSearch.Listed(emptyList())
        return when (submodule.index) {
            SubmoduleIndex.UNREAD -> SpellingSearch.Failed
            SubmoduleIndex.READ ->
                when (val search = search(git, path.inside + spellingArguments(spellings, patterns))) {
                    SpellingSearch.Failed -> search
                    is SpellingSearch.Listed -> SpellingSearch.Listed(search.files.map(path::file))
                }
        }
    }

    /** The pathspecs of the domain's directory inside the submodule at [path], or null when no file lies in both. */
    private fun patternsIn(path: SubmodulePath): List<String>? {
        val directory = domain?.directory?.trimEnd('/').orEmpty()
        return when {
            patterns == null || patterns == sourcePatterns || "${path.value}/".startsWith("$directory/") ->
                sourcePatterns
            directory.startsWith(path.file("")) -> patternsBelow(pathspec(directory.removePrefix(path.file(""))))
            else -> null
        }
    }
}

/** What one `git grep` printed. */
private sealed interface SpellingSearch {
    data class Listed(val files: List<String>) : SpellingSearch

    data object Failed : SpellingSearch
}

/** git exits 1 when no file spells a name. */
private fun search(git: AffectedGit, arguments: List<String>): SpellingSearch =
    when (val run = git.run(arguments)) {
        AffectedGitRun.Unavailable,
        AffectedGitRun.OverLimit -> SpellingSearch.Failed
        is AffectedGitRun.Exited ->
            when (run.status) {
                0 ->
                    when (val names = nulSeparated(run.output)) {
                        is Refinement.Rejected -> SpellingSearch.Failed
                        is Refinement.Refined -> SpellingSearch.Listed(names.value)
                    }
                1 -> SpellingSearch.Listed(emptyList())
                else -> SpellingSearch.Failed
            }
    }

/**
 * `git grep` for the source files that [patterns] hold and that git does not ignore, tracked or not, that spell any of
 * [spellings] as a word. With `--untracked`, git also leaves out a tracked file that an ignore rule matches.
 */
internal fun spellingArguments(spellings: Set<String>, patterns: List<String> = sourcePatterns): List<String> =
    listOf("-c", "core.quotePath=false", "grep", "-l", "-z", "-w", "-F", "--untracked", "--no-color") +
        spellings.sorted().flatMap { listOf("-e", it) } +
        patterns

/**
 * The pathspecs that hold the removed check to the domain's directory, before any file counts toward a limit. git
 * matches `*` across `/`, so the directory, a slash and `*.kt` hold each Kotlin file below the directory. Null where
 * the directory is not a plain relative path, which a pathspec cannot hold exactly.
 */
internal fun removedPatterns(domain: CliSourceDomain?): List<String>? {
    val directory = domain?.directory?.trimEnd('/') ?: return sourcePatterns
    if (directory.isEmpty() || directory == ".") return sourcePatterns
    if (!plainDirectory(directory)) return null
    return patternsBelow(directory)
}

private fun patternsBelow(directory: String): List<String> = sourcePatterns.map {
    if (it == "--") it else "$directory/$it"
}

/** A colon at the start gives a pathspec another meaning. */
private fun pathspec(directory: String): String = if (directory.startsWith(':')) "./$directory" else directory

private fun plainDirectory(directory: String): Boolean =
    directory.none { it in PATHSPEC_SPECIAL } &&
        directory.first() != ':' &&
        directory.split('/').all { it.isNotEmpty() && it != "." && it != ".." }

private const val PATHSPEC_SPECIAL = "*?[]\\"

/** Source sets and source policies need the compiler's model of the workspace; the removed check has no such model. */
private fun CliSourceDomain.beyondDirectory(): Boolean =
    sourceSets != null ||
        sourcePolicy == CliSourcePolicy.PRODUCTION_ONLY ||
        generatedSources == CliGeneratedSources.EXCLUDE

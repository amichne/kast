package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement

/** Why the uses of one removed declaration are not proven to be every use that is left. */
internal sealed interface AffectedRemovedReason : AffectedReason {
    /** The declaration has a trait through which a use need not spell its name, or need not fail to compile. */
    data class Trait(val name: String, val trait: AffectedCensusTrait) : AffectedRemovedReason {
        override val text: String
            get() = "REMOVED_${trait.name}:$name"
    }

    /** A declaration of the same name is left, so a use can bind to it with no error. */
    data class StillDeclared(val name: String) : AffectedRemovedReason {
        override val text: String
            get() = "REMOVED_STILL_DECLARED:$name"
    }

    /** The compiler search for a declaration of the same name did not prove its answer. */
    data class SearchUnproven(val name: String) : AffectedRemovedReason {
        override val text: String
            get() = "REMOVED_SEARCH_UNPROVEN:$name"
    }

    /** git did not list the files that spell the name. */
    data class TextSearchFailed(val name: String) : AffectedRemovedReason {
        override val text: String
            get() = "REMOVED_TEXT_SEARCH_FAILED:$name"
    }

    /** The text search leaves out each submodule, and the relation scope holds one or more. */
    data class SubmodulesUnsearched(val name: String) : AffectedRemovedReason {
        override val text: String
            get() = "REMOVED_SUBMODULES_UNSEARCHED:$name"
    }

    /** More files spell the name than one declaration may check, or the command checked as many files as it may. */
    data class CheckLimit(val name: String) : AffectedRemovedReason {
        override val text: String
            get() = "REMOVED_CHECK_LIMIT:$name"
    }

    /**
     * The relation domain names source sets, production sources only or no generated sources. No check of a removal can
     * hold a file to those, so the uses are listed from every source file the directory holds.
     */
    data class DomainUnapplied(val name: String) : AffectedRemovedReason {
        override val text: String
            get() = "REMOVED_DOMAIN_UNAPPLIED:$name"
    }

    /** A type alias in [file] spells the name, so a use through the alias need not spell it. */
    data class TypeAliased(val name: String, val file: String) : AffectedRemovedReason {
        override val text: String
            get() = "REMOVED_TYPE_ALIASED:$name:$file"
    }

    /** The compiler did not prove every diagnostic of a file that spells the name. */
    data class DiagnosticsUnproven(val name: String, val file: String) : AffectedRemovedReason {
        override val text: String
            get() = "REMOVED_DIAGNOSTICS_UNPROVEN:$name:$file"
    }
}

/** The uses of one removed declaration that no longer compile, and why they are not proven to be all of them. */
internal data class AffectedRemovedUses(
    val production: List<String>,
    val tests: List<String>,
    val inDiff: AffectedInDiff,
    val reasons: List<AffectedRemovedReason>,
)

/** Where the text search for removed names looks: the directory of [domain], without the files of [submodules]. */
internal class AffectedRemovedScope(private val domain: CliSourceDomain?, submodules: List<SubmodulePath>) {
    /** Null when the directory cannot be a pathspec. */
    val patterns: List<String>? = removedPatterns(domain)
    private val submodulesUnsearched = submodules.any { it.meets(domain) }

    /** Why the search does not prove each use of [name]. */
    fun unproven(name: String): List<AffectedRemovedReason> =
        listOfNotNull(
            AffectedRemovedReason.DomainUnapplied(name).takeIf {
                patterns == null || domain?.beyondDirectory() == true
            },
            AffectedRemovedReason.SubmodulesUnsearched(name).takeIf { submodulesUnsearched },
        )
}

/**
 * Finds the uses of removed declarations. git lists the files that spell a name; text only chooses where to look. The
 * compiler then checks each such file: an error at a spelling of the name is a use that the removal broke. A use that
 * still compiles binds to another declaration, so a removal whose name is still declared is never proven.
 */
internal class AffectedRemovedCheck(
    private val git: AffectedGit,
    private val pager: RetainedPager,
    private val files: SitesFiles,
    private val diagnostics: AffectedDiagnostics,
    private val scope: AffectedRemovedScope,
    private val readers: AffectedReaders,
) {
    /** What the reads of one command found: they run before any removal is judged, and each answers once. */
    private class Evidence(
        /** For each name that its own file no longer declares, whether another declaration of it is proven absent. */
        val searches: Map<String, AffectedRemovedReason?>,
        /** The diagnostics of each file that the command may check; a file past the limit has none. */
        val checked: Map<String, AffectedDiagnosticRead>,
    )

    /** The files that can hold a use of one removal, and the spellings that name it there. */
    private class Spelled(val names: Set<String>, val files: Refinement<List<String>, AffectedRemovedReason>)

    /** The uses of each of [removals], in their order. */
    fun uses(removals: List<AffectedRemoval>, ranges: List<AffectedRange>): List<AffectedRemovedUses> {
        val names = removals.filter { it.remaining == 0 }.map { it.declaration.name }.distinct()
        val searches = names.zip(readers.each(names, ::declaredElsewhere)).toMap()
        val spelled = readers.each(removals, ::spelled)
        // The limit admits files in removal order, so which files are checked never depends on the overlap of reads.
        val admitted =
            spelled
                .mapNotNull { (it.files as? Refinement.Refined)?.value }
                .filter { it.size <= AFFECTED_REMOVED_FILES }
                .flatten()
                .distinct()
                .take(AFFECTED_CHECKED_FILES)
        val evidence = Evidence(searches, admitted.zip(readers.each(admitted, diagnostics::check)).toMap())
        return removals.zip(spelled) { removal, files -> uses(removal, files, evidence, ranges) }
    }

    private fun spelled(removal: AffectedRemoval): Spelled {
        val declaration = removal.declaration
        val language = AffectedLanguage.of(removal.file) ?: AffectedLanguage.KOTLIN
        val spellings = affectedSpellings(declaration.name, declaration.kind, language)
        return Spelled(spellings, spellingFiles(declaration.name, spellings))
    }

    private fun uses(
        removal: AffectedRemoval,
        spelled: Spelled,
        evidence: Evidence,
        ranges: List<AffectedRange>,
    ): AffectedRemovedUses {
        val declaration = removal.declaration
        val name = declaration.name
        val reasons = mutableListOf<AffectedRemovedReason>()
        declaration.traits.sorted().mapTo(reasons) { AffectedRemovedReason.Trait(name, it) }
        if (removal.remaining > 0) reasons += AffectedRemovedReason.StillDeclared(name)
        else evidence.searches[name]?.let(reasons::add)
        reasons += scope.unproven(name)
        val candidates =
            when (val listed = spelled.files) {
                is Refinement.Rejected -> return unlisted(reasons + listed.failure)
                is Refinement.Refined -> listed.value
            }
        if (candidates.size > AFFECTED_REMOVED_FILES) return unlisted(reasons + AffectedRemovedReason.CheckLimit(name))
        val broken = mutableListOf<Pair<String, Int>>()
        for (file in candidates) {
            when (val check = checkFile(file, evidence.checked[file], spelled.names)) {
                FileCheck.Limit -> {
                    reasons += AffectedRemovedReason.CheckLimit(name)
                    break
                }
                FileCheck.Unproven -> reasons += AffectedRemovedReason.DiagnosticsUnproven(name, file)
                is FileCheck.Broken -> {
                    check.lines.mapTo(broken) { file to it }
                    if (check.typeAlias) reasons += AffectedRemovedReason.TypeAliased(name, file)
                }
            }
        }
        // Each broken use inside a changed range of its file is in the diff; every other is in a test or production
        // file.
        val (inDiff, outside) = broken.partition { (file, line) -> ranges.any { it.holds(file, line) } }
        val (tests, production) = outside.map { (file, line) -> "$file:$line" }.partition { isTestPath(it) }
        return AffectedRemovedUses(
            production = production,
            tests = tests,
            inDiff = AffectedInDiff.of(inDiff.map { it.first }),
            reasons = reasons.distinct(),
        )
    }

    /** What the diagnostics of one file that spells the name prove. */
    private sealed interface FileCheck {
        /** The lines of the errors at a spelling or an import alias of the name, and whether a type alias spells it. */
        data class Broken(val lines: List<Int>, val typeAlias: Boolean) : FileCheck

        data object Unproven : FileCheck

        /** The command has checked as many files as it may. */
        data object Limit : FileCheck
    }

    private fun checkFile(file: String, read: AffectedDiagnosticRead?, spellings: Set<String>): FileCheck {
        val errors =
            when (read) {
                null -> return FileCheck.Limit
                AffectedDiagnosticRead.Qualified,
                AffectedDiagnosticRead.Rejected -> return FileCheck.Unproven
                is AffectedDiagnosticRead.Checked -> read.errors
            }
        // A file that compiles holds no use that the removal broke, through an alias or not.
        if (errors.isEmpty()) return FileCheck.Broken(emptyList(), typeAlias = false)
        val text = files.read(file)?.let(::kastText) ?: return FileCheck.Unproven
        val aliases = affectedAliases(text, AffectedLanguage.of(file) ?: AffectedLanguage.KOTLIN, spellings)
        val lines = brokenLines(text, errors, spellings + aliases.names) ?: return FileCheck.Unproven
        return FileCheck.Broken(lines, aliases.typeAlias)
    }

    private fun declaredElsewhere(name: String): AffectedRemovedReason? {
        val read = pager.read(searchAction(name), searchOutput, rowSerializer, PageAdmission.PARTIAL)
        if (read !is Refinement.Refined) return AffectedRemovedReason.SearchUnproven(name)
        if (read.value.rows.isNotEmpty()) return AffectedRemovedReason.StillDeclared(name)
        if (read.value.qualified || !read.value.first.proven(read.value.evidenceComplete))
            return AffectedRemovedReason.SearchUnproven(name)
        return null
    }

    /** The files that spell any of [spellings] as a word; git exits 1 when none does. */
    private fun spellingFiles(name: String, spellings: Set<String>): Refinement<List<String>, AffectedRemovedReason> {
        val failed = Refinement.Rejected(AffectedRemovedReason.TextSearchFailed(name))
        return when (val run = git.run(spellingArguments(spellings, scope.patterns ?: sourcePatterns))) {
            AffectedGitRun.Unavailable,
            AffectedGitRun.OverLimit -> failed
            is AffectedGitRun.Exited ->
                when (run.status) {
                    0 ->
                        when (val names = nulSeparated(run.output)) {
                            is Refinement.Rejected -> failed
                            is Refinement.Refined -> Refinement.Refined(names.value)
                        }
                    1 -> Refinement.Refined(emptyList())
                    else -> failed
                }
        }
    }

    /** The lines of the errors whose range spells a name, or null when an error lies outside the [text]. */
    private fun brokenLines(text: String, errors: List<AffectedError>, spellings: Set<String>): List<Int>? =
        errors.mapNotNull { error ->
            if (
                error.startInclusive < 0 ||
                    error.endExclusive > text.length ||
                    error.startInclusive > error.endExclusive
            )
                return null
            val spelled = text.substring(error.startInclusive, error.endExclusive).substringAfterLast('.').trim('`')
            if (spelled !in spellings) return@mapNotNull null
            1 + (0 until error.startInclusive).count { text[it] == '\n' }
        }
}

/** A name spelled by more files than this is checked by no file: its uses are not listed. */
internal const val AFFECTED_REMOVED_FILES = 64

/** One command checks the diagnostics of at most this many files. */
internal const val AFFECTED_CHECKED_FILES = 128

/**
 * `git grep` for the source files that [patterns] hold, tracked or untracked but not ignored, that spell any of
 * [spellings] as a word.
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
    return sourcePatterns.map { if (it == "--") it else "$directory/$it" }
}

/** Whether a source file can lie both in this submodule and in [domain]. */
private fun SubmodulePath.meets(domain: CliSourceDomain?): Boolean {
    val directory = domain?.directory?.trimEnd('/').orEmpty()
    return directory.isEmpty() || directory == "." || !plainDirectory(directory) || meets(directory)
}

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

/** `query --name NAME --name-match exact --fields name,location --retain` with the page budget. */
internal fun searchAction(name: String): CliAction =
    CliAction.Run(
        source = CliSource.Search(name, CliNameMatch.EXACT, null, null, null),
        steps = null,
        terminalStep = CliTerminal.Emit(searchOutput),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
    )

private val searchOutput = CliOutput.Symbols(listOf(CliField.NAME, CliField.LOCATION))

/** The removed declarations of a diff, and every reason their uses are not proven. */
internal class AffectedRemovedList(val entries: List<AffectedRemovedEntry>, val reasons: List<AffectedReason>)

/** A removal is listed unchecked once the command has checked [AFFECTED_REMOVALS] of them. */
internal const val AFFECTED_REMOVALS = 64

internal fun unchecked(reason: AffectedRemovedReason): AffectedRemovedUses = unlisted(listOf(reason))

/** No use of the removal is listed, for [reasons]. */
private fun unlisted(reasons: List<AffectedRemovedReason>): AffectedRemovedUses =
    AffectedRemovedUses(
        production = emptyList(),
        tests = emptyList(),
        inDiff = AffectedInDiff.NONE,
        reasons = reasons,
    )

/** An unnamed companion is listed as Companion; its removed members are removals of their own. */
internal fun unnamedCompanion(removal: AffectedRemoval): Boolean = removal.declaration.unnamedCompanion

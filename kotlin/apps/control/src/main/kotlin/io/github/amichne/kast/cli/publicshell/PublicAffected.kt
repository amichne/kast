package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CompletenessGap
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * `report affected --base REV [relation scope] [--accepted-completeness=partial]`: the base revision is git's, the
 * scope applies to each use list.
 */
internal data class AffectedRequest(
    val base: String,
    val domain: CliSourceDomain?,
    /**
     * The answer that each use list accepts. A partial use list adds its confirmed uses and names its gaps. The
     * declaration listings, the supers walk and the check of removed declarations accept only a complete answer
     * whatever this says, because they decide which declarations have no use left.
     */
    val acceptedCompleteness: CliAcceptedCompleteness = CliAcceptedCompleteness.COMPLETE,
)

/** Why the answer is not proven complete, as the text of one reason of its completeness. */
internal sealed interface AffectedReason {
    val text: String

    data class DeclarationsRejected(val rejection: AffectedListingRejection, val file: String) : AffectedReason {
        override val text: String
            get() = "DECLARATIONS_REJECTED:${rejection.text}:$file"
    }

    data class DeclarationsQualified(val file: String) : AffectedReason {
        override val text: String
            get() = "DECLARATIONS_PARTIAL:$file"
    }

    data class DeclarationsIncomplete(val file: String) : AffectedReason {
        override val text: String
            get() = "DECLARATIONS_INCOMPLETE:$file"
    }

    /** The file cannot be numbered as Kast numbers it, or a declaration lies outside it. */
    data class DeclarationsUnplaced(val file: String) : AffectedReason {
        override val text: String
            get() = "DECLARATIONS_UNPLACED:$file"
    }

    data class SupersIncomplete(val name: String) : AffectedReason {
        override val text: String
            get() = "SUPERS_INCOMPLETE:$name"
    }

    /** A supers row that cannot be named stopped the walk, so no overridden member is listed. */
    data class SupersRejected(val refusal: AffectedRowRefusal) : AffectedReason {
        override val text: String
            get() = "SUPERS_REJECTED:${refusal.name}"
    }

    /** An untracked source file is in no diff, so its declarations are not read. */
    data object UntrackedSources : AffectedReason {
        override val text: String = "UNTRACKED_SOURCES"
    }

    /** The diff holds no line of a changed submodule, so a changed declaration in it is not read. */
    data object ChangedSubmodules : AffectedReason {
        override val text: String = "CHANGED_SUBMODULES"
    }
}

/**
 * The uses of one target that the diff leaves, or the document that stopped their list. [cause] says why the list is
 * not complete, and is null when it is.
 */
internal data class AffectedUses(
    val cause: AffectedUsesCause?,
    val production: List<String>,
    val tests: List<String>,
    val inDiff: AffectedInDiff,
    val completeness: SitesCompleteness?,
    val rejection: JsonElement?,
)

/** The uses of one declaration that the diff itself edits, counted by whether their file is in a test source set. */
internal data class AffectedInDiff(val production: Int, val tests: Int) {
    val total: Int
        get() = production + tests

    companion object {
        val NONE = AffectedInDiff(production = 0, tests = 0)

        /** Counts each use at a file path. */
        fun of(files: List<String>): AffectedInDiff {
            val (tests, production) = files.partition(::isTestPath)
            return AffectedInDiff(production = production.size, tests = tests.size)
        }
    }
}

/** The declarations of every changed file that hold a changed line, before the supers walk. */
private class AffectedDeclarations {
    val targets = mutableListOf<AffectedTarget>()
    val reasons = mutableListOf<AffectedReason>()
    val scripts = mutableListOf<String>()

    /** For each file whose declarations the compiler listed, the names it listed. */
    val listed = mutableMapOf<String, Set<String>>()

    /** Each changed line inside no declaration, with its file, in diff order. */
    val unmapped = mutableListOf<Pair<String, Int>>()

    /**
     * The changed declarations, proven only while each reason here is absent: a reason names a file whose listing can
     * lack a changed declaration, and an untracked source file or a changed submodule can declare some that the diff
     * does not hold.
     */
    fun references(changes: AffectedChanges): AffectedChangedReferences =
        if (reasons.isEmpty() && changes.unread().isEmpty())
            AffectedChangedReferences.Proven(targets.map(AffectedTarget::ref).distinct())
        else AffectedChangedReferences.Unproven
}

/** The changes that the diff does not hold, so each declaration in them is missing from the report. */
private fun AffectedChanges.unread(): List<AffectedReason> =
    listOfNotNull(
        AffectedReason.UntrackedSources.takeIf { untracked.isNotEmpty() },
        AffectedReason.ChangedSubmodules.takeIf { submodules.changed.isNotEmpty() },
    )

/**
 * For each declaration a diff changes, the code that uses it and that the diff does not edit. Each use list covers one
 * declaration through the sites core, with callable references listed: a callable reference such as `::f` passes `f` as
 * a value, and a changed signature breaks it as surely as a call.
 */
internal class AffectedCollector(
    private val git: AffectedGit,
    private val tool: SitesTool,
    private val files: SitesFiles,
    private val diagnostics: AffectedDiagnostics,
    private val readers: AffectedReaders,
) {
    private val pager = RetainedPager(tool)

    fun collect(request: AffectedRequest): Refinement<AffectedReport, AffectedRefusalReason> {
        val changes =
            when (val read = affectedChanges(git, request.base)) {
                is Refinement.Rejected -> return read
                is Refinement.Refined -> read.value
            }
        val declared = declarations(changes.diff.ranges)
        val changed = declared.references(changes)
        val reasons = declared.reasons
        val targets = declared.targets.toMutableList()
        when (val supers = AffectedSupersWalk(pager, files, readers).walk(declared.targets)) {
            is AffectedSupers.Rejected -> reasons += AffectedReason.SupersRejected(supers.refusal)
            is AffectedSupers.Listed -> {
                reasons += supers.unproven.map(AffectedReason::SupersIncomplete)
                targets += supers.members
            }
        }
        reasons += changes.unread()
        val entries = mutableListOf<AffectedEntry>()
        val lists = readers.each(targets) { uses(it, request, changes.diff.ranges) }
        for ((target, list) in targets.zip(lists)) {
            val uses =
                when (val listed = list) {
                    is Refinement.Rejected -> return listed
                    is Refinement.Refined -> listed.value
                }
            entries += AffectedEntry.of(target, uses)
            // A qualified file is named once by its own reason.
            uses.cause
                ?.takeUnless { it == AffectedUsesCause.DeclarationsQualified }
                ?.let { reasons += AffectedUsesIncomplete(target.name, target.file, it) }
        }
        val removed = removed(changes, declared, request.domain)
        reasons += removed.reasons
        // The last read, so its result expires as late as it can.
        val changedSet = retainChangedSet(pager, changed)
        return Refinement.Refined(
            AffectedReport(
                completeness = reportCompleteness(reasons, entries, removed.entries),
                base = request.base,
                changed = entries,
                changedSet = changedSet,
                removed = removed.entries,
                unmappedLines = declared.unmapped.size,
                unmappedRanges = unmappedRanges(declared.unmapped),
                deletedFiles = changes.diff.deleted,
                untrackedSources = changes.untracked,
                changedSubmodules = changes.submodules.changed.map(SubmodulePath::value),
                scriptsOutsideSourceRoots = declared.scripts,
            )
        )
    }

    /**
     * The report is complete only when no reason names a part it does not prove and every list is complete. A reason is
     * a gap in coverage; each list adds its own gaps.
     */
    private fun reportCompleteness(
        reasons: List<AffectedReason>,
        changed: List<AffectedEntry>,
        removed: List<AffectedRemovedEntry>,
    ): ReportCompleteness =
        ReportCompleteness.of(
            (if (reasons.isEmpty()) emptyList() else listOf(CompletenessGap.NOT_EXHAUSTIVE)) +
                (changed.map(AffectedEntry::completeness) + removed.map(AffectedRemovedEntry::completeness)).flatMap(
                    ReportCompleteness::gaps
                ),
            reasons.map(AffectedReason::text),
        )

    /**
     * The declarations the diff removes and the uses of each that no longer compile. Past [AFFECTED_REMOVALS], a
     * removal is listed unchecked. A file whose census is not proven qualifies each removal it names, as one can be
     * missing.
     */
    private fun removed(
        changes: AffectedChanges,
        declared: AffectedDeclarations,
        domain: CliSourceDomain?,
    ): AffectedRemovedList {
        val diff = changes.diff
        val census = affectedRemovals(diff, files, declared.listed, declared.scripts.toSet())
        val scope = AffectedRemovedScope(domain, changes.submodules.held)
        val check = AffectedRemovedCheck(git, pager, files, diagnostics, scope, readers)
        val unproven = census.reasons.map(AffectedCensusReason::file).toSet()
        val removals = census.removals.filterNot(::unnamedCompanion)
        val admitted = removals.take(AFFECTED_REMOVALS)
        val checked =
            admitted.zip(check.uses(admitted, diff.ranges)) +
                removals.drop(AFFECTED_REMOVALS).map {
                    it to unchecked(AffectedRemovedReason.CheckLimit(it.declaration.name))
                }
        return AffectedRemovedList(
            checked.map { (removal, uses) -> AffectedRemovedEntry.of(removal, uses, removal.file !in unproven) },
            census.reasons + checked.flatMap { it.second.reasons },
        )
    }

    private fun declarations(ranges: List<AffectedRange>): AffectedDeclarations {
        val declared = AffectedDeclarations()
        val listings = AffectedListings(pager)
        val changedFiles = ranges.map(AffectedRange::file).distinct()
        for ((file, listing) in changedFiles.zip(readers.each(changedFiles, listings::list))) {
            val changed = ranges.filter { it.file == file }
            val lines = changed.flatMap { range -> (range.first..range.last).map { file to it } }
            when (listing) {
                AffectedListing.ScriptOutsideSourceRoots -> declared.scripts += file
                is AffectedListing.Rejected -> {
                    declared.reasons += AffectedReason.DeclarationsRejected(listing.rejection, file)
                    declared.unmapped += lines
                }
                is AffectedListing.Listed -> {
                    declared.listed[file] = listing.declarations.map(AffectedDeclaration::name).toSet()
                    val mapping =
                        files.read(file)?.let(SitesSourceLines::of)?.let { source ->
                            mapAffectedDeclarations(listing.declarations, source, changed)
                        }
                    if (mapping == null) {
                        declared.reasons += AffectedReason.DeclarationsUnplaced(file)
                        declared.unmapped += lines
                        continue
                    }
                    when (listing.proof) {
                        AffectedProof.COMPLETE -> Unit
                        AffectedProof.PARTIAL -> declared.reasons += AffectedReason.DeclarationsQualified(file)
                        AffectedProof.INCOMPLETE -> declared.reasons += AffectedReason.DeclarationsIncomplete(file)
                    }
                    declared.unmapped += mapping.unmapped.map { file to it }
                    declared.targets +=
                        mapping.mapped.map { mapped ->
                            AffectedTarget(
                                ref = mapped.declaration.ref,
                                kind = mapped.declaration.kind,
                                file = file,
                                name = mapped.declaration.name,
                                change = AffectedChange.Declared(mapped.first, mapped.last),
                                qualified = listing.proof != AffectedProof.COMPLETE,
                            )
                        }
                }
            }
        }
        return declared
    }

    private fun uses(
        target: AffectedTarget,
        affected: AffectedRequest,
        ranges: List<AffectedRange>,
    ): Refinement<AffectedUses, AffectedRefusalReason> {
        // Only each site's position is read, so its line text is left out.
        val request =
            SitesRequest(
                target.ref,
                affected.domain,
                SitesCallableReferences.LISTED,
                SitesAccounting.OMITTED,
                SitesLineText.OMITTED,
                affected.acceptedCompleteness,
            )
        val outcome = SitesCollector(tool, files).collect(request)
        val rejection =
            when (outcome) {
                is SitesOutcome.Reported -> return Refinement.Refined(classified(outcome.report, target, ranges))
                is SitesStop.Refused -> refusalDocument(outcome.reason)
                is SitesStop.Passed ->
                    try {
                        Json.parseToJsonElement(outcome.output.text)
                    } catch (_: SerializationException) {
                        return Refinement.Rejected(AffectedRefusalReason.USES_UNREADABLE)
                    }
            }
        return Refinement.Refined(
            AffectedUses(
                cause = outcome.cause(),
                production = emptyList(),
                tests = emptyList(),
                inDiff = AffectedInDiff.NONE,
                completeness = null,
                rejection = rejection,
            )
        )
    }
}

/** Each site inside a changed range of its file is in the diff; every other site is in a test or production file. */
private fun classified(report: SitesReport, target: AffectedTarget, ranges: List<AffectedRange>): AffectedUses {
    val production = mutableListOf<String>()
    val tests = mutableListOf<String>()
    val inDiff = mutableListOf<String>()
    for (site in report.sites) {
        when {
            ranges.any { it.holds(site.file, site.line) } -> inDiff += site.file
            isTestPath(site.file) -> tests += "${site.file}:${site.line}"
            else -> production += "${site.file}:${site.line}"
        }
    }
    val completeness = report.completeness
    val gaps = completeness.gaps
    val cause =
        when {
            gaps.isNotEmpty() -> AffectedUsesCause.Incomplete(gaps)
            target.qualified -> AffectedUsesCause.DeclarationsQualified
            else -> null
        }
    return AffectedUses(
        cause = cause,
        production = production,
        tests = tests,
        inDiff = AffectedInDiff.of(inDiff),
        completeness = completeness,
        rejection = null,
    )
}

/**
 * A file in a Gradle test source set by the src/SET/ path convention: test, testFixtures, integrationTest, jvmTest and
 * the like. A file outside the convention counts as production, so its uses stay listed.
 */
private val testPath = Regex("/src/(test/|test[A-Z][^/]*/|[^/]*Tests?/)")

internal fun isTestPath(file: String): Boolean = testPath.containsMatchIn("/$file")

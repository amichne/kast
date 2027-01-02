package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.protocol.contract.CompletenessGap
import io.github.amichne.kast.protocol.contract.QueryProofModelDocument
import io.github.amichne.kast.protocol.wire.presentation.CompilerSignatureCliDocument
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

/** The declaration kinds a symbols page names, as it spells them. */
@Serializable
internal enum class AffectedKind {
    CLASSLIKE,
    CONSTRUCTOR,
    ENUM_ENTRY,
    FUNCTION,
    PROPERTY,
    TYPE_ALIAS,
}

/** A row of a symbols page. Any other row type is outside the affected contract and fails the decode. */
@Serializable
internal sealed interface AffectedRowDocument {
    @Serializable
    @SerialName("EXACT_SYMBOL")
    data class ExactSymbol(
        /** An issued exact reference, copied unchanged; query admission owns its syntax. */
        val ref: String,
        val kind: AffectedKind,
        val name: String? = null,
        val location: AffectedLocationDocument? = null,
        val signature: CompilerSignatureCliDocument? = null,
    ) : AffectedRowDocument
}

@Serializable internal data class AffectedLocationDocument(val file: String, val range: AffectedRangeDocument)

/** UTF-16 offsets in the file as Kast numbers it. */
@Serializable
internal data class AffectedRangeDocument(
    @SerialName("start_inclusive") val startInclusive: Int,
    @SerialName("end_exclusive") val endExclusive: Int,
)

/** The fields of a rejected query document that name why a listing proved no rows. */
@Serializable
internal data class AffectedRejectedDocument(
    val status: AffectedRejectedStatus,
    val rejection: AffectedRejectionDocument? = null,
)

@Serializable
internal enum class AffectedRejectedStatus {
    REJECTED
}

/**
 * One rejection. [type] and a string [reason] are Kast's own spellings, copied after a character check; [reason] is
 * dynamic because some rejection types carry no string reason. [detail] is decoded only for a completion rejection.
 */
@Serializable
internal data class AffectedRejectionDocument(
    val type: String,
    val reason: JsonElement? = null,
    val detail: JsonElement? = null,
)

/** The detail of a completion rejection: where its proven rows are retained, if anywhere. */
@Serializable internal data class AffectedCompletionDetailDocument(val evidence: AffectedEvidenceDocument)

@Serializable
internal data class AffectedEvidenceDocument(
    val type: AffectedEvidenceType,
    /** An issued retained-result reference, copied unchanged; restoration checks its basis. */
    val result: String? = null,
)

@Serializable
internal enum class AffectedEvidenceType {
    RETAINED,
    UNAVAILABLE,
}

/** The report of `report affected`, in the field order the recipe shell printed. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class AffectedReport(
    /** Complete only when every list is; its reasons name each part that keeps the answer partial. */
    val completeness: ReportCompleteness,
    val base: String,
    val changed: List<AffectedEntry>,
    /** The changed declarations as one retained result, or why there is none. */
    @SerialName("changed_set") val changedSet: AffectedChangedSet,
    val removed: List<AffectedRemovedEntry>,
    @SerialName("unmapped_lines") val unmappedLines: Int,
    @SerialName("unmapped_ranges") val unmappedRanges: List<String>,
    @SerialName("deleted_files") val deletedFiles: List<String>,
    @SerialName("untracked_sources") val untrackedSources: List<String>,
    /** Each submodule whose source can differ from the base and whose changes git cannot read. */
    @SerialName("changed_submodules") val changedSubmodules: List<String>,
    @SerialName("scripts_outside_source_roots") val scriptsOutsideSourceRoots: List<String>,
) {
    /**
     * The measured part of this report's value: reviews given it found every omitted call they were shown, and the same
     * lists without it found three in four.
     */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val request: String = AFFECTED_REQUEST
}

internal const val AFFECTED_REQUEST =
    "Check every use listed in changed against the diff. Report each use that the diff breaks as its own finding, " +
        "at that use's file and line."

/**
 * One changed declaration, or one member that a changed declaration overrides, and its uses outside the diff. A changed
 * declaration has [first] and [last]; an overridden member has [overriddenBy] instead. [rejection] is the document that
 * stopped the uses list: a Kast reply, copied whole, or a recipe refusal.
 */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal class AffectedEntry
private constructor(
    val name: String,
    /** An issued exact reference, copied unchanged; query admission owns its syntax. */
    val ref: String,
    val kind: AffectedKind,
    val file: String,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val first: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val last: Int? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) @SerialName("overridden_by") val overriddenBy: String? = null,
    /**
     * Whether the list holds every use: the gaps of its read, and of its file's declarations. A reason names what the
     * gaps do not, such as Kast's rejection `COMPLETION_UNPROVEN/INCOMPLETE_EXECUTION/PROVIDER_INCOMPLETE`.
     */
    val completeness: ReportCompleteness,
    val production: List<String>,
    val tests: List<String>,
    /** The sum of [productionInDiff] and [testsInDiff]. */
    @SerialName("uses_in_diff") val usesInDiff: Int,
    @SerialName("production_in_diff") val productionInDiff: Int,
    @SerialName("tests_in_diff") val testsInDiff: Int,
    /** The counts and proof model of the use list, absent when a reply stopped the list before its report. */
    val summary: AffectedUsesSummary?,
    val rejection: JsonElement?,
) {
    companion object {
        fun of(declaration: AffectedTarget, uses: AffectedUses): AffectedEntry {
            val (first, last, overriddenBy) =
                when (val change = declaration.change) {
                    is AffectedChange.Declared -> Triple(change.first, change.last, null)
                    is AffectedChange.Overridden -> Triple(null, null, change.by)
                }
            return AffectedEntry(
                name = declaration.name,
                ref = declaration.ref,
                kind = declaration.kind,
                file = declaration.file,
                first = first,
                last = last,
                overriddenBy = overriddenBy,
                completeness =
                    ReportCompleteness.of(
                        uses.completeness?.gaps.orEmpty() + uses.cause?.gaps().orEmpty(),
                        listOfNotNull(uses.cause?.detail),
                    ),
                production = uses.production,
                tests = uses.tests,
                usesInDiff = uses.inDiff.total,
                productionInDiff = uses.inDiff.production,
                testsInDiff = uses.inDiff.tests,
                summary = uses.completeness?.let(AffectedUsesSummary::of),
                rejection = uses.rejection,
            )
        }
    }
}

/** What a use list's read counted and under which proof model. Its state and gaps are its row's completeness. */
@Serializable
internal data class AffectedUsesSummary(
    val failures: Int?,
    val omissions: Int?,
    val total: Int,
    @SerialName("excluded_callback_calls") val excludedCallbackCalls: Int,
    @SerialName("proof_model") val proofModel: QueryProofModelDocument,
) {
    companion object {
        fun of(listed: SitesCompleteness) =
            AffectedUsesSummary(
                listed.failures,
                listed.omissions,
                listed.total,
                listed.excludedCallbackCalls,
                listed.proofModel,
            )
    }
}

/**
 * One declaration of the base revision that the diff removes, at its line in the base file, and each use of it outside
 * the diff that no longer compiles. Every listed use is broken. [unchecked] names why more uses can be left.
 */
@Serializable
internal class AffectedRemovedEntry
private constructor(
    val name: String,
    val kind: AffectedKind,
    val file: String,
    @SerialName("base_line") val baseLine: Int,
    /** Whether every broken use is listed; its reasons name why more uses can be left. */
    val completeness: ReportCompleteness,
    val production: List<String>,
    val tests: List<String>,
    /** The sum of [productionInDiff] and [testsInDiff]. */
    @SerialName("uses_in_diff") val usesInDiff: Int,
    @SerialName("production_in_diff") val productionInDiff: Int,
    @SerialName("tests_in_diff") val testsInDiff: Int,
) {
    companion object {
        /** [proven] is false when the census of the file is not proven, so the removal may name a wrong declaration. */
        fun of(removal: AffectedRemoval, uses: AffectedRemovedUses, proven: Boolean): AffectedRemovedEntry {
            val declaration = removal.declaration
            return AffectedRemovedEntry(
                name = declaration.name,
                kind = declaration.kind,
                file = removal.file,
                baseLine = declaration.line,
                completeness =
                    if (proven && uses.reasons.isEmpty()) ReportCompleteness.COMPLETE
                    else
                        ReportCompleteness.of(
                            listOf(CompletenessGap.NOT_EXHAUSTIVE),
                            uses.reasons.map(AffectedReason::text),
                        ),
                production = uses.production,
                tests = uses.tests,
                usesInDiff = uses.inDiff.total,
                productionInDiff = uses.inDiff.production,
                testsInDiff = uses.inDiff.tests,
            )
        }
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class AffectedRefusal(
    /** First, as the recipe shell reads a refusal from its opening characters. */
    @EncodeDefault(EncodeDefault.Mode.ALWAYS) val type: SitesRefusalType = SitesRefusalType.RECIPE_REJECTED,
    @kotlinx.serialization.SerialName("failure") val reason: AffectedRefusalReason,
)

/** Each reason the affected command states no report, with the shell status it exits with. */
@Serializable
internal enum class AffectedRefusalReason(val exit: PublicShellExit) {
    /** No git executable is on the caller's PATH, or it did not start. */
    GIT_UNAVAILABLE(PublicShellExit.RUNTIME),
    /** The base names no commit. */
    BASE_UNRESOLVED(PublicShellExit.INPUT),
    /** git did not print a diff that parses, or it printed more than the limit. */
    DIFF_UNREADABLE(PublicShellExit.IO),
    /** git did not list the untracked source files. */
    UNTRACKED_UNREADABLE(PublicShellExit.IO),
    /** git did not list the submodules, or not those that differ from the base. */
    SUBMODULES_UNREADABLE(PublicShellExit.IO),
    /** git quoted a changed file name, because it holds a quote, a backslash or a control character. */
    PATH_NOT_REPRESENTABLE(PublicShellExit.IO),
    /** A use list stopped with a reply that is not one JSON document. */
    USES_UNREADABLE(PublicShellExit.PROTOCOL),
}

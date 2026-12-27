package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.QueryResultRetention
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement

/**
 * The declarations of the working tree that a diff changes, as one retained result that a later query can combine. A
 * member that a changed declaration overrides is not in it, because the diff does not change that member. A removed
 * declaration has no reference in the working tree, so it is not in it either.
 *
 * A query takes a retained result as a complete set and can prove absence from it, so a set that can lack a changed
 * declaration is never retained.
 */
@Serializable
internal sealed interface AffectedChangedSet {
    /** Every changed declaration, in one retained result. */
    @Serializable
    @SerialName("RETAINED")
    data class Retained(
        /** An issued retained-result reference, copied unchanged. */
        val result: String
    ) : AffectedChangedSet

    /** The diff changes no declaration of the working tree. */
    @Serializable @SerialName("EMPTY") data object Empty : AffectedChangedSet

    /** A changed declaration can be missing. The completeness of the report names each file that leaves it open. */
    @Serializable @SerialName("UNPROVEN") data object Unproven : AffectedChangedSet

    /** The diff changes more declarations than one query takes as references. */
    @Serializable @SerialName("OVER_LIMIT") data class OverLimit(val limit: Int) : AffectedChangedSet

    /** Kast did not retain the set: its reply, copied whole, or a recipe refusal. */
    @Serializable @SerialName("REJECTED") data class Rejected(val rejection: JsonElement) : AffectedChangedSet
}

/** What the listings of a diff's files prove about its changed declarations. */
internal sealed interface AffectedChangedReferences {
    /** The exact reference of every changed declaration of the working tree. */
    data class Proven(val references: List<String>) : AffectedChangedReferences

    data object Unproven : AffectedChangedReferences
}

/** Retains the changed declarations as one result, where the listings prove all of them. */
internal fun retainChangedSet(pager: RetainedPager, changed: AffectedChangedReferences): AffectedChangedSet =
    when (changed) {
        AffectedChangedReferences.Unproven -> AffectedChangedSet.Unproven
        is AffectedChangedReferences.Proven ->
            when {
                changed.references.isEmpty() -> AffectedChangedSet.Empty
                changed.references.size > AFFECTED_SET_REFERENCES ->
                    AffectedChangedSet.OverLimit(AFFECTED_SET_REFERENCES)
                else -> retained(pager, changed.references)
            }
    }

private fun retained(pager: RetainedPager, references: List<String>): AffectedChangedSet =
    when (val read = pager.first(changedSetAction(references), rowSerializer, PageAdmission.COMPLETE)) {
        is Refinement.Rejected -> AffectedChangedSet.Rejected(read.failure.rejectionDocument())
        is Refinement.Refined ->
            when (val retention = read.value.retention) {
                is QueryResultRetention.Retained -> AffectedChangedSet.Retained(retention.reference.value)
                QueryResultRetention.NotRequested ->
                    AffectedChangedSet.Rejected(refusalDocument(SitesRefusalReason.PAGES_NOT_RETAINED))
            }
    }

private fun SitesStop.rejectionDocument(): JsonElement =
    when (this) {
        is SitesStop.Refused -> refusalDocument(reason)
        is SitesStop.Passed ->
            try {
                Json.parseToJsonElement(output.text)
            } catch (_: SerializationException) {
                refusalDocument(SitesRefusalReason.PAGE_UNREADABLE)
            }
    }

internal fun refusalDocument(reason: SitesRefusalReason): JsonElement =
    sitesReportJson.encodeToJsonElement(SitesRefusal.serializer(), SitesRefusal(reason = reason))

/** The most exact references that the public query contract takes in one source. */
internal const val AFFECTED_SET_REFERENCES = 1000

/** `query --ref REF... --fields name,location --retain` with the page budget. */
internal fun changedSetAction(references: List<String>): CliAction =
    CliAction.Run(
        source = CliSource.References(references),
        steps = null,
        terminalStep = CliTerminal.Emit(listingOutput),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
    )

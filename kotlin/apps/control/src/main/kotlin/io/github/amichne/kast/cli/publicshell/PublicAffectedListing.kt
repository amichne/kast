package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.rpc.ToolRpcFailure
import io.github.amichne.kast.cli.rpc.ToolRpcReply
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Why a file's declarations were not listed, as the reason text of a `DECLARATIONS_REJECTED` entry. */
internal sealed interface AffectedListingRejection {
    val text: String

    /** Kast's own rejection type and, when it names one, its reason, such as execution-rejected/REASON. */
    data class Kast(val type: String, val reason: String?) : AffectedListingRejection {
        override val text: String
            get() = if (reason == null) type else "$type/$reason"
    }

    /** The tool refused the request before any query ran. */
    data class Failure(val failure: ToolRpcFailure) : AffectedListingRejection {
        override val text: String
            get() = "rejected/${failure.name}"
    }

    /** A reply whose answer the public shell would not print as complete or qualified, named by its exit. */
    data class Delivery(val exit: PublicShellExit) : AffectedListingRejection {
        override val text: String
            get() = "exit/${exit.name}"
    }

    /** A page that this command could not read. */
    data class Refused(val reason: SitesRefusalReason) : AffectedListingRejection {
        override val text: String
            get() = reason.name
    }

    /** A listed row that cannot be mapped. */
    data class Row(val refusal: AffectedRowRefusal) : AffectedListingRejection {
        override val text: String
            get() = refusal.name
    }

    /** A rejected document that names no rejection type. */
    data object Unreported : AffectedListingRejection {
        override val text: String = "unreported"
    }
}

/** Why one listed or overridden row cannot be used. */
internal enum class AffectedRowRefusal {
    NAME_UNAVAILABLE,
    LOCATION_UNAVAILABLE,
    /** A listed row of a file other than the one listed. */
    LOCATION_OUTSIDE_FILE,
    EXACT_REF_UNAVAILABLE,
    SIGNATURE_UNAVAILABLE,
    LINE_UNAVAILABLE,
}

/** What proves a listing: all of it, its rows only, or neither its coverage nor all of its evidence. */
internal enum class AffectedProof {
    COMPLETE,
    QUALIFIED,
    INCOMPLETE,
}

internal sealed interface AffectedListing {
    data class Listed(val declarations: List<AffectedDeclaration>, val proof: AffectedProof) : AffectedListing

    /**
     * A Kotlin script outside every imported source root, such as a build script, is compiled apart from the sources,
     * so no source file can use its declarations.
     */
    data object ScriptOutsideSourceRoots : AffectedListing

    data class Rejected(val rejection: AffectedListingRejection) : AffectedListing
}

/**
 * Lists the declarations of one changed file. A refused listing keeps the rows it proved: the file is then mapped with
 * them and stays qualified, because a declaration missing from the rows could hold a changed line.
 */
internal class AffectedListings(private val pager: RetainedPager) {
    fun list(file: String): AffectedListing =
        when (val read = pager.read(listingAction(file), listingOutput, rowSerializer, PageAdmission.QUALIFIED)) {
            is Refinement.Refined -> listed(file, read.value.rows, proofOf(read.value))
            is Refinement.Rejected ->
                when (val stop = read.failure) {
                    is SitesStop.Refused -> AffectedListing.Rejected(AffectedListingRejection.Refused(stop.reason))
                    is SitesStop.Passed -> passed(file, stop)
                }
        }

    private fun passed(file: String, stop: SitesStop.Passed): AffectedListing =
        when (val reply = stop.reply) {
            is ToolRpcReply.RejectedDocument -> rejected(file, reply)
            is ToolRpcReply.Rejected -> AffectedListing.Rejected(AffectedListingRejection.Failure(reply.failure))
            is ToolRpcReply.Complete,
            is ToolRpcReply.Qualified,
            is ToolRpcReply.Catalog -> AffectedListing.Rejected(AffectedListingRejection.Delivery(stop.output.exit))
        }

    private fun rejected(file: String, reply: ToolRpcReply.RejectedDocument): AffectedListing {
        val rejection =
            when (val decoded = decode(reply.document, AffectedRejectedDocument.serializer(), PAGE_UNREADABLE)) {
                is Refinement.Rejected ->
                    return AffectedListing.Rejected(AffectedListingRejection.Refused(PAGE_UNREADABLE))
                is Refinement.Refined -> decoded.value.rejection
            } ?: return AffectedListing.Rejected(AffectedListingRejection.Unreported)
        retainedCompletion(rejection)?.let { result ->
            val proven = pager.read(retainedAction(result), listingOutput, rowSerializer, PageAdmission.QUALIFIED)
            if (proven is Refinement.Refined && proven.value.rows.isNotEmpty())
                return listed(file, proven.value.rows, AffectedProof.QUALIFIED)
        }
        val named = kastRejection(rejection)
        if (file.endsWith(".kts") && named == outsideEverySourceRoot) return AffectedListing.ScriptOutsideSourceRoots
        return AffectedListing.Rejected(named)
    }

    private fun listed(file: String, rows: List<AffectedRowDocument>, proof: AffectedProof): AffectedListing =
        when (val declarations = declarations(file, rows)) {
            is Refinement.Rejected -> AffectedListing.Rejected(AffectedListingRejection.Row(declarations.failure))
            is Refinement.Refined -> AffectedListing.Listed(declarations.value, proof)
        }
}

private val PAGE_UNREADABLE = SitesRefusalReason.PAGE_UNREADABLE
private const val COMPLETION_UNPROVEN = "COMPLETION_UNPROVEN"

/** Where an unproven completion retains its proven rows; null for any other rejection, or when none is retained. */
internal fun retainedCompletion(rejection: AffectedRejectionDocument): String? {
    if (rejection.type != COMPLETION_UNPROVEN) return null
    val detail = rejection.detail as? JsonObject ?: return null
    val evidence =
        (decode(detail, AffectedCompletionDetailDocument.serializer(), PAGE_UNREADABLE) as? Refinement.Refined)
            ?.value
            ?.evidence
    return evidence?.result?.takeIf { evidence.type == AffectedEvidenceType.RETAINED }
}

/** Kast's reason for a directory that meets no imported source root at all. */
private val outsideEverySourceRoot =
    AffectedListingRejection.Kast("execution-rejected", "discovery-directory-outside-source-roots")

private val rejectionType = Regex("[A-Za-z_-]+")
private val rejectionReason = Regex("[a-z-]+")

/** Kast's spelling of a rejection, copied only when it is one of the identifier forms Kast prints. */
private fun kastRejection(rejection: AffectedRejectionDocument): AffectedListingRejection {
    if (!rejectionType.matches(rejection.type)) return AffectedListingRejection.Unreported
    val reason = (rejection.reason as? JsonPrimitive)?.takeIf { it.isString }?.content
    return AffectedListingRejection.Kast(rejection.type, reason?.takeIf(rejectionReason::matches))
}

private fun proofOf(read: RetainedRows<AffectedRowDocument>): AffectedProof =
    when {
        read.qualified -> AffectedProof.QUALIFIED
        read.first.proven(read.evidenceComplete) -> AffectedProof.COMPLETE
        else -> AffectedProof.INCOMPLETE
    }

/** A complete page proves its answer: exhaustive coverage, no failure or omission, and all evidence read. */
internal fun SitesPageDocument<*>.proven(evidenceComplete: Boolean): Boolean {
    val summary = evidenceSummary ?: return false
    return status == SitesPageStatus.COMPLETE &&
        coverage.exhaustive &&
        summary.failureCount.value == 0 &&
        summary.omissionCount.value == 0 &&
        evidenceComplete
}

/**
 * The listed rows as declarations of [file]. A constructor has no name of its own, so it takes the name of the smallest
 * class that holds it.
 */
private fun declarations(
    file: String,
    rows: List<AffectedRowDocument>,
): Refinement<List<AffectedDeclaration>, AffectedRowRefusal> {
    val placed = rows.map { row ->
        val symbol =
            when (row) {
                is AffectedRowDocument.ExactSymbol -> row
            }
        val location = symbol.location ?: return Refinement.Rejected(AffectedRowRefusal.LOCATION_UNAVAILABLE)
        if (location.file != file) return Refinement.Rejected(AffectedRowRefusal.LOCATION_OUTSIDE_FILE)
        AffectedDeclaration(
            symbol.ref,
            symbol.kind,
            location.range.startInclusive,
            location.range.endExclusive,
            symbol.name.orEmpty(),
        )
    }
    return Refinement.Refined(
        placed.map { declaration ->
            if (declaration.name.isNotEmpty()) return@map declaration
            val owner =
                placed
                    .filter { it.kind == AffectedKind.CLASSLIKE && it.name.isNotEmpty() && it.contains(declaration) }
                    .minByOrNull { it.size }
            if (declaration.kind != AffectedKind.CONSTRUCTOR || owner == null)
                return Refinement.Rejected(AffectedRowRefusal.NAME_UNAVAILABLE)
            declaration.copy(name = owner.name)
        }
    )
}

internal val rowSerializer = AffectedRowDocument.serializer()

/** Rows with their names and UTF-16 ranges. */
private val listingOutput = CliOutput.Symbols(listOf(CliField.NAME, CliField.LOCATION))

/** Every kind: a constructor is listed only on request, as it has no name of its own. */
private val listedKinds =
    listOf(
        CliAllKind.CLASS,
        CliAllKind.CONSTRUCTOR,
        CliAllKind.ENUM_ENTRY,
        CliAllKind.FUNCTION,
        CliAllKind.PROPERTY,
        CliAllKind.TYPE_ALIAS,
    )

/** `query --all --in FILE --kind ... --fields name,location --retain` with the page budget. */
internal fun listingAction(file: String): CliAction =
    CliAction.Run(
        source = CliSource.All(listedKinds, CliDirectory(file, null)),
        steps = null,
        terminalStep = CliTerminal.Emit(listingOutput),
        retention = CliRetention.RETAIN,
        executionBudget = sitesBudget,
    )

/** `result read --ref RESULT --cursor 0 --output symbols --fields name,location` with the page budget. */
internal fun retainedAction(result: String): CliAction =
    CliAction.ReadResult(result, 0, null, listingOutput, sitesBudget)

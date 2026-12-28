package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocumentFailure
import io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint
import io.github.amichne.kast.protocol.contract.ProtocolStringConstraint
import io.github.amichne.kast.protocol.contract.RuleWaiverTerms
import java.time.LocalDate
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** The format of a baseline file. A later format gets the next number, and this Kast then refuses the file. */
internal const val RULE_BASELINE_FORMAT = 1

/** A committed list of the calls that one rule accepts: older than the rule, or waived by a person until a date. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class RuleBaselineDocument(
    val type: RuleBaselineType,
    @ProtocolIntegerConstraint(minimum = 1, maximum = 1) val format: Int,
    /** The id of the rule file. */
    @ProtocolStringConstraint(pattern = RULE_ID_PATTERN) val rule: String,
    /** The declaration key of the function that the rule forbids, so a rule with a new target needs a new baseline. */
    val target: String,
    val entries: List<RuleBaselineEntryDocument>,
    /** The calls that a person accepts until a date. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val waivers: List<RuleWaiverDocument> = emptyList(),
)

@Serializable
internal enum class RuleBaselineType {
    RULE_BASELINE
}

/** One declaration that calls the target. It has no file and no line, so it stays valid when the declaration moves. */
@Serializable
internal data class RuleBaselineEntryDocument(
    @SerialName("declaration_key") val declarationKey: String,
    /** The exact number of its calls. */
    @ProtocolIntegerConstraint(minimum = 1) val calls: Int,
)

/**
 * The JSON Pointer of one entry or waiver in the file. A message names it, because diagnostics hold no value from an
 * input.
 */
@JvmInline
internal value class RuleBaselineLocation private constructor(val pointer: String) {
    companion object {
        fun entry(index: Int): RuleBaselineLocation = RuleBaselineLocation("/entries/$index")

        fun waiver(index: Int): RuleBaselineLocation = RuleBaselineLocation("/waivers/$index")
    }
}

/** Why a file is not a baseline of the rule that Kast checks. */
internal sealed interface RuleBaselineFailure : PublicCliInputFailure {
    data class Unread(val reason: PublicInputReadFailure) : RuleBaselineFailure

    data object Malformed : RuleBaselineFailure

    data class UnsupportedFormat(val format: Int) : RuleBaselineFailure

    data object OtherRule : RuleBaselineFailure

    data object OtherTarget : RuleBaselineFailure

    data class InvalidKey(val at: RuleBaselineLocation, val reason: DeclarationKeyDocumentFailure) : RuleBaselineFailure

    data class InvalidCount(val at: RuleBaselineLocation) : RuleBaselineFailure

    data class RepeatedKey(val at: RuleBaselineLocation) : RuleBaselineFailure

    data class InvalidWaiver(val at: RuleBaselineLocation, val problem: RuleWaiverProblem) : RuleBaselineFailure
}

/** Why a rule accepts the calls of one declaration, and how many. */
internal sealed interface RuleAcceptance {
    val calls: Int

    /** The calls are older than the rule. */
    data class Entry(override val calls: Int) : RuleAcceptance

    data class Waived(override val calls: Int, val waiver: RuleWaiver) : RuleAcceptance
}

/** What a rule accepts in each declaration. A declaration has one entry or one waiver, so its calls count once. */
@JvmInline
internal value class RuleBaseline private constructor(val acceptances: Map<DeclarationKeyDocument, RuleAcceptance>) {
    companion object {
        /** The baseline of [file], which must name [rule] and its target. */
        fun admit(file: JsonObject, rule: Rule): Refinement<RuleBaseline, RuleBaselineFailure> {
            val header =
                when (val read = decodeRule(headerJson, RuleBaselineHeader.serializer(), file)) {
                    is Refinement.Rejected -> return Refinement.Rejected(RuleBaselineFailure.Malformed)
                    is Refinement.Refined -> read.value
                }
            if (header.version != RULE_BASELINE_FORMAT)
                return Refinement.Rejected(RuleBaselineFailure.UnsupportedFormat(header.version))
            val document =
                when (val read = decodeRule(Json, RuleBaselineDocument.serializer(), file)) {
                    is Refinement.Rejected -> return Refinement.Rejected(RuleBaselineFailure.Malformed)
                    is Refinement.Refined -> read.value
                }
            return when {
                document.rule != rule.id.value -> Refinement.Rejected(RuleBaselineFailure.OtherRule)
                document.target != rule.constraint.targetKey.value ->
                    Refinement.Rejected(RuleBaselineFailure.OtherTarget)
                else -> acceptances(document)
            }
        }

        private fun acceptances(document: RuleBaselineDocument): Refinement<RuleBaseline, RuleBaselineFailure> {
            val acceptances = mutableMapOf<DeclarationKeyDocument, RuleAcceptance>()
            for ((index, entry) in document.entries.withIndex()) {
                val location = RuleBaselineLocation.entry(index)
                val accepted = RuleAcceptance.Entry(entry.calls)
                when (val placed = acceptances.place(location, entry.declarationKey, accepted)) {
                    is Refinement.Rejected -> return placed
                    is Refinement.Refined -> Unit
                }
            }
            for ((index, entry) in document.waivers.withIndex()) {
                val location = RuleBaselineLocation.waiver(index)
                val waiver =
                    when (val admitted = RuleWaiver.admit(entry)) {
                        is Refinement.Rejected ->
                            return Refinement.Rejected(RuleBaselineFailure.InvalidWaiver(location, admitted.failure))
                        is Refinement.Refined -> RuleAcceptance.Waived(entry.calls, admitted.value)
                    }
                when (val placed = acceptances.place(location, entry.declarationKey, waiver)) {
                    is Refinement.Rejected -> return placed
                    is Refinement.Refined -> Unit
                }
            }
            return Refinement.Refined(RuleBaseline(acceptances))
        }

        private fun MutableMap<DeclarationKeyDocument, RuleAcceptance>.place(
            at: RuleBaselineLocation,
            raw: String,
            acceptance: RuleAcceptance,
        ): Refinement<Unit, RuleBaselineFailure> =
            when (val key = DeclarationKeyDocument.parse(raw)) {
                is Refinement.Rejected -> Refinement.Rejected(RuleBaselineFailure.InvalidKey(at, key.failure))
                is Refinement.Refined ->
                    when {
                        acceptance.calls < 1 -> Refinement.Rejected(RuleBaselineFailure.InvalidCount(at))
                        put(key.value, acceptance) != null -> Refinement.Rejected(RuleBaselineFailure.RepeatedKey(at))
                        else -> Refinement.Refined(Unit)
                    }
            }
    }
}

/** Read before the whole file, so that a later format is named as such and not as a malformed file. */
@Serializable private data class RuleBaselineHeader(val type: RuleBaselineType, @SerialName("format") val version: Int)

/** Why the baseline does not accept the calls of a declaration as they are. "Entry" is an entry or a waiver here. */
@Serializable
internal enum class RuleBaselineState {
    /** The declaration has more calls than its entry accepts. Each of its calls is a violation. */
    EXCEEDED,
    /** The last day of the waiver is over. Each call of the declaration is a violation. */
    EXPIRED,
    /** Kast read the whole scope, and the declaration has fewer calls than its entry says. */
    STALE,
    /** Kast found fewer calls than the entry says, and did not prove that it found and named them all. */
    NOT_CONFIRMED,
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class RuleBaselineDifference(
    @SerialName("declaration_key") val declarationKey: String,
    val state: RuleBaselineState,
    /** The number of calls in the entry. */
    val calls: Int,
    /** The number of calls that Kast found. */
    val found: Int,
    /** Present when a waiver accepts the calls. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val waiver: RuleWaiverTerms? = null,
)

/** What a check says about its baseline. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class RuleBaselineReport(
    /** The number of entries in the file. */
    val entries: Int,
    /** The number of calls that the entries accept and that Kast found. `violations` does not list them. */
    @SerialName("accepted_calls") val acceptedCalls: Int,
    val differences: List<RuleBaselineDifference>,
    /** Present when the file has waivers. Only then does the result depend on the date. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val waived: RuleWaiverReport? = null,
)

/**
 * Whether every call in scope is among the calls that Kast found. An entry is stale only then, and only if each call
 * has a caller with a key: a call without one can belong to the entry.
 */
internal enum class RuleCallsRead {
    ALL,
    CONFIRMED_ONLY,
}

/** One call that a waiver accepts, before Kast finds its line. */
internal data class RuleWaivedReference(
    val reference: RuleReferenceDocument,
    val key: DeclarationKeyDocument,
    val waiver: RuleWaiver,
)

/** Every call that Kast found, on the one side of the baseline where it belongs. */
internal data class RuleBaselineComparison(
    val violations: List<RuleReferenceDocument>,
    /** The number of calls that entries accept. */
    val accepted: Int,
    val waived: List<RuleWaivedReference>,
    val differences: List<RuleBaselineDifference>,
    /** The waivers in force that accept a call which Kast did not find, and that can still be in the source. */
    val unconfirmedWaivers: Set<DeclarationKeyDocument>,
)

/**
 * Compares exact counts, so one more call in a listed declaration fails and a removed one leaves no room behind. A
 * waiver accepts its calls when [today] is not after its last day.
 */
internal fun RuleBaseline.compare(
    found: List<RuleCall>,
    read: RuleCallsRead,
    today: LocalDate,
): RuleBaselineComparison {
    val counts = found.mapNotNull { it.caller.key() }.groupingBy { it }.eachCount()
    val named = if (found.any { it.caller.key() == null }) RuleCallsRead.CONFIRMED_ONLY else read
    val uses = acceptances.mapValues { (key, acceptance) -> acceptance.use(counts[key] ?: 0, named, today) }
    val violations = mutableListOf<RuleReferenceDocument>()
    val waived = mutableListOf<RuleWaivedReference>()
    var accepted = 0
    for (call in found) when (val side = side(call, uses)) {
        RuleCallSide.Violation -> violations += call.reference
        RuleCallSide.Entry -> accepted += 1
        is RuleCallSide.Waived -> waived += RuleWaivedReference(call.reference, side.key, side.waiver)
    }
    return RuleBaselineComparison(
        violations = violations,
        accepted = accepted,
        waived = waived,
        differences =
            uses
                .flatMap { (key, use) ->
                    when (use) {
                        RuleAcceptanceUse.Exact -> emptyList()
                        is RuleAcceptanceUse.Different -> listOf(difference(key, acceptances.getValue(key), use))
                    }
                }
                .sortedWith(compareBy(byCodePoint, RuleBaselineDifference::declarationKey)),
        unconfirmedWaivers =
            uses.filter { (key, use) -> use.leavesCallsOpen() && acceptances.getValue(key).waives(today) }.keys,
    )
}

/** Where one call belongs. */
private sealed interface RuleCallSide {
    data object Violation : RuleCallSide

    data object Entry : RuleCallSide

    data class Waived(val key: DeclarationKeyDocument, val waiver: RuleWaiver) : RuleCallSide
}

private fun RuleBaseline.side(call: RuleCall, uses: Map<DeclarationKeyDocument, RuleAcceptanceUse>): RuleCallSide =
    when (val caller = call.caller) {
        is RuleCaller.Unnamed -> RuleCallSide.Violation
        is RuleCaller.Keyed ->
            if (uses[caller.key]?.acceptsCalls() != true) RuleCallSide.Violation
            else
                when (val acceptance = acceptances.getValue(caller.key)) {
                    is RuleAcceptance.Entry -> RuleCallSide.Entry
                    is RuleAcceptance.Waived -> RuleCallSide.Waived(caller.key, acceptance.waiver)
                }
    }

/** An entry or a waiver beside the calls that Kast found. */
private sealed interface RuleAcceptanceUse {
    data object Exact : RuleAcceptanceUse

    data class Different(val state: RuleBaselineState, val found: Int) : RuleAcceptanceUse
}

private fun RuleAcceptanceUse.acceptsCalls(): Boolean =
    when (this) {
        RuleAcceptanceUse.Exact -> true
        is RuleAcceptanceUse.Different ->
            when (state) {
                RuleBaselineState.EXCEEDED,
                RuleBaselineState.EXPIRED -> false
                RuleBaselineState.STALE,
                RuleBaselineState.NOT_CONFIRMED -> true
            }
    }

private fun RuleAcceptanceUse.leavesCallsOpen(): Boolean =
    when (this) {
        RuleAcceptanceUse.Exact -> false
        is RuleAcceptanceUse.Different ->
            when (state) {
                RuleBaselineState.NOT_CONFIRMED -> true
                RuleBaselineState.EXCEEDED,
                RuleBaselineState.EXPIRED,
                RuleBaselineState.STALE -> false
            }
    }

private fun RuleAcceptance.waives(today: LocalDate): Boolean =
    when (this) {
        is RuleAcceptance.Entry -> false
        is RuleAcceptance.Waived -> !expired(today)
    }

private fun RuleAcceptance.use(found: Int, read: RuleCallsRead, today: LocalDate): RuleAcceptanceUse =
    when {
        found > 0 && expired(today) -> RuleAcceptanceUse.Different(RuleBaselineState.EXPIRED, found)
        found == calls -> RuleAcceptanceUse.Exact
        found > calls -> RuleAcceptanceUse.Different(RuleBaselineState.EXCEEDED, found)
        else ->
            when (read) {
                RuleCallsRead.ALL -> RuleAcceptanceUse.Different(RuleBaselineState.STALE, found)
                RuleCallsRead.CONFIRMED_ONLY -> RuleAcceptanceUse.Different(RuleBaselineState.NOT_CONFIRMED, found)
            }
    }

private fun RuleAcceptance.expired(today: LocalDate): Boolean =
    when (this) {
        is RuleAcceptance.Entry -> false
        is RuleAcceptance.Waived -> today.isAfter(waiver.expires)
    }

private fun difference(
    key: DeclarationKeyDocument,
    acceptance: RuleAcceptance,
    use: RuleAcceptanceUse.Different,
): RuleBaselineDifference =
    RuleBaselineDifference(
        declarationKey = key.value,
        state = use.state,
        calls = acceptance.calls,
        found = use.found,
        waiver =
            when (acceptance) {
                is RuleAcceptance.Entry -> null
                is RuleAcceptance.Waived -> acceptance.waiver.terms()
            },
    )

internal fun RuleBaseline.report(
    comparison: RuleBaselineComparison,
    waived: List<RuleWaivedCall>,
    today: LocalDate,
): RuleBaselineReport {
    val waivers = acceptances.values.count { it is RuleAcceptance.Waived }
    return RuleBaselineReport(
        entries = acceptances.size - waivers,
        acceptedCalls = comparison.accepted,
        differences = comparison.differences,
        waived = if (waivers == 0) null else RuleWaiverReport(waivers, today.toString(), waived),
    )
}

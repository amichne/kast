package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocument
import io.github.amichne.kast.protocol.contract.DeclarationKeyDocumentFailure
import io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint
import io.github.amichne.kast.protocol.contract.ProtocolStringConstraint
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** The format of a baseline file. A later format gets the next number, and this Kast then refuses the file. */
internal const val RULE_BASELINE_FORMAT = 1

/** A committed list of the calls that one rule accepts, because they are older than the rule. */
@Serializable
internal data class RuleBaselineDocument(
    val type: RuleBaselineType,
    @ProtocolIntegerConstraint(minimum = 1, maximum = 1) val format: Int,
    /** The id of the rule file. */
    @ProtocolStringConstraint(pattern = RULE_ID_PATTERN) val rule: String,
    /** The declaration key of the function that the rule forbids, so a rule with a new target needs a new baseline. */
    val target: String,
    val entries: List<RuleBaselineEntryDocument>,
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

/** The JSON Pointer of one entry in the file. A message names it, because diagnostics hold no value from an input. */
@JvmInline
internal value class RuleBaselineLocation private constructor(val pointer: String) {
    companion object {
        fun entry(index: Int): RuleBaselineLocation = RuleBaselineLocation("/entries/$index")
    }
}

/** Why a file is not a baseline of the rule that Kast checks. */
internal sealed interface RuleBaselineFailure : PublicCliInputFailure {
    data class Unread(val reason: PublicInputReadFailure) : RuleBaselineFailure

    data object Malformed : RuleBaselineFailure

    data class UnsupportedFormat(val format: Int) : RuleBaselineFailure

    data object OtherRule : RuleBaselineFailure

    data object OtherTarget : RuleBaselineFailure

    data class InvalidKey(val at: RuleBaselineLocation, val reason: DeclarationKeyDocumentFailure) :
        RuleBaselineFailure

    data class InvalidCount(val at: RuleBaselineLocation) : RuleBaselineFailure

    data class RepeatedKey(val at: RuleBaselineLocation) : RuleBaselineFailure
}

/** The number of calls that a rule accepts in each declaration. */
@JvmInline
internal value class RuleBaseline private constructor(val calls: Map<DeclarationKeyDocument, Int>) {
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
                else -> entries(document.entries)
            }
        }

        private fun entries(documents: List<RuleBaselineEntryDocument>): Refinement<RuleBaseline, RuleBaselineFailure> {
            val calls = mutableMapOf<DeclarationKeyDocument, Int>()
            for ((index, entry) in documents.withIndex()) {
                val at = RuleBaselineLocation.entry(index)
                val key =
                    when (val parsed = DeclarationKeyDocument.parse(entry.declarationKey)) {
                        is Refinement.Rejected ->
                            return Refinement.Rejected(RuleBaselineFailure.InvalidKey(at, parsed.failure))
                        is Refinement.Refined -> parsed.value
                    }
                if (entry.calls < 1) return Refinement.Rejected(RuleBaselineFailure.InvalidCount(at))
                if (calls.put(key, entry.calls) != null)
                    return Refinement.Rejected(RuleBaselineFailure.RepeatedKey(at))
            }
            return Refinement.Refined(RuleBaseline(calls))
        }
    }
}

/** Read before the whole file, so that a later format is named as such and not as a malformed file. */
@Serializable private data class RuleBaselineHeader(val type: RuleBaselineType, @SerialName("format") val version: Int)

/** Why the calls that Kast found differ from an entry of the baseline. */
@Serializable
internal enum class RuleBaselineState {
    /** The declaration has more calls than its entry accepts. Each of its calls is a violation. */
    EXCEEDED,
    /** Kast read the whole scope, and the declaration has fewer calls than its entry says. */
    STALE,
    /** Kast found fewer calls than the entry says, and did not prove that it found and named them all. */
    NOT_CONFIRMED,
}

@Serializable
internal data class RuleBaselineDifference(
    @SerialName("declaration_key") val declarationKey: String,
    val state: RuleBaselineState,
    /** The number of calls in the entry. */
    val calls: Int,
    /** The number of calls that Kast found. */
    val found: Int,
)

/** What a check says about its baseline. */
@Serializable
internal data class RuleBaselineReport(
    /** The number of entries in the file. */
    val entries: Int,
    /** The number of calls that the baseline accepts and that Kast found. `violations` does not list them. */
    @SerialName("accepted_calls") val acceptedCalls: Int,
    val differences: List<RuleBaselineDifference>,
)

/**
 * Whether every call in scope is among the calls that Kast found. An entry is stale only then, and only if each call
 * has a caller with a key: a call without one can belong to the entry.
 */
internal enum class RuleCallsRead {
    ALL,
    CONFIRMED_ONLY,
}

/** The calls that a baseline does not accept, and its report. */
internal data class RuleBaselineComparison(
    val violations: List<RuleReferenceDocument>,
    val report: RuleBaselineReport,
)

/** Compares exact counts, so one more call in a listed declaration fails and a removed one leaves no room behind. */
internal fun RuleBaseline.compare(found: List<RuleCall>, read: RuleCallsRead): RuleBaselineComparison {
    val named = if (found.any { it.caller.key() == null }) RuleCallsRead.CONFIRMED_ONLY else read
    val counts = found.mapNotNull { it.caller.key() }.groupingBy { it }.eachCount()
    val differences = calls.flatMap { (key, accepted) ->
        val present = counts[key] ?: 0
        when (val use = entryUse(accepted, present, named)) {
            RuleEntryUse.Exact -> emptyList()
            is RuleEntryUse.Different ->
                listOf(
                    RuleBaselineDifference(
                        declarationKey = key.value,
                        state = use.state,
                        calls = accepted,
                        found = present,
                    )
                )
        }
    }
    val exceeded = differences.filter { it.state == RuleBaselineState.EXCEEDED }.map { it.declarationKey }.toSet()
    val (accepted, violations) =
        found.partition { call ->
            val key = call.caller.key()
            key != null && key in calls && key.value !in exceeded
        }
    return RuleBaselineComparison(
        violations.map { it.reference },
        RuleBaselineReport(
            entries = calls.size,
            acceptedCalls = accepted.size,
            differences = differences.sortedWith(compareBy(byCodePoint, RuleBaselineDifference::declarationKey)),
        ),
    )
}

/** An entry of the baseline beside the calls that Kast found. */
private sealed interface RuleEntryUse {
    data object Exact : RuleEntryUse

    data class Different(val state: RuleBaselineState) : RuleEntryUse
}

private fun entryUse(accepted: Int, found: Int, read: RuleCallsRead): RuleEntryUse =
    when {
        found == accepted -> RuleEntryUse.Exact
        found > accepted -> RuleEntryUse.Different(RuleBaselineState.EXCEEDED)
        else ->
            when (read) {
                RuleCallsRead.ALL -> RuleEntryUse.Different(RuleBaselineState.STALE)
                RuleCallsRead.CONFIRMED_ONLY -> RuleEntryUse.Different(RuleBaselineState.NOT_CONFIRMED)
            }
    }

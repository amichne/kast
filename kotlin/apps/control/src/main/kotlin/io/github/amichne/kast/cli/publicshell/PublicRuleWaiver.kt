package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.ProtocolIntegerConstraint
import io.github.amichne.kast.protocol.contract.ProtocolStringConstraint
import java.time.LocalDate
import java.time.format.DateTimeParseException
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The calls of one declaration that a person accepts for a limited time. */
@Serializable
internal data class RuleWaiverDocument(
    @SerialName("declaration_key") val declarationKey: String,
    /** The exact number of its calls. */
    @ProtocolIntegerConstraint(minimum = 1) val calls: Int,
    /** Who answers for the calls, such as a team or an account name. */
    @ProtocolStringConstraint(pattern = WAIVER_TEXT_PATTERN) val owner: String,
    /** Why the calls are necessary now. */
    @ProtocolStringConstraint(pattern = WAIVER_TEXT_PATTERN) val reason: String,
    /** The last day on which the waiver accepts the calls, as a date in UTC such as `2027-03-31`. */
    @ProtocolStringConstraint(pattern = WAIVER_DATE_PATTERN) val expires: String,
)

/** Which field of a waiver a check cannot use. */
internal enum class RuleWaiverProblem {
    OWNER_BLANK,
    REASON_BLANK,
    EXPIRES_NOT_A_DATE,
}

/** An accepted exception: a person, a reason and an end. */
internal data class RuleWaiver
private constructor(
    val owner: String,
    val reason: String,
    val expires: LocalDate,
) {
    fun terms(): RuleWaiverTerms = RuleWaiverTerms(owner, reason, expires.toString())

    companion object {
        private val date = Regex(WAIVER_DATE_PATTERN)

        fun admit(document: RuleWaiverDocument): Refinement<RuleWaiver, RuleWaiverProblem> =
            when {
                document.owner.isBlank() -> Refinement.Rejected(RuleWaiverProblem.OWNER_BLANK)
                document.reason.isBlank() -> Refinement.Rejected(RuleWaiverProblem.REASON_BLANK)
                else ->
                    when (val expires = parseDate(document.expires)) {
                        is Refinement.Rejected -> expires
                        is Refinement.Refined ->
                            Refinement.Refined(RuleWaiver(document.owner, document.reason, expires.value))
                    }
            }

        private fun parseDate(raw: String): Refinement<LocalDate, RuleWaiverProblem> =
            if (!date.matches(raw)) Refinement.Rejected(RuleWaiverProblem.EXPIRES_NOT_A_DATE)
            else
                try {
                    Refinement.Refined(LocalDate.parse(raw))
                } catch (_: DateTimeParseException) {
                    Refinement.Rejected(RuleWaiverProblem.EXPIRES_NOT_A_DATE)
                }
    }
}

/** What a report says about a waiver, so that a reader knows whom to ask. */
@Serializable internal data class RuleWaiverTerms(val owner: String, val reason: String, val expires: String)

/** One call that a waiver accepts. */
@Serializable
internal data class RuleWaivedCall(
    val site: SitesSite,
    @SerialName("declaration_key") val declarationKey: String,
    val waiver: RuleWaiverTerms,
)

/** What a check says about the waivers of a baseline. */
@Serializable
internal data class RuleWaiverReport(
    /** The number of waivers in the file. */
    val waivers: Int,
    /** The date in UTC with which Kast compared each `expires`. */
    @SerialName("checked_on") val checkedOn: String,
    /** Each call that a waiver accepts. `violations` does not list them. */
    val calls: List<RuleWaivedCall>,
)

private const val WAIVER_TEXT_PATTERN = "\\S"
private const val WAIVER_DATE_PATTERN = "^[0-9]{4}-[0-9]{2}-[0-9]{2}$"

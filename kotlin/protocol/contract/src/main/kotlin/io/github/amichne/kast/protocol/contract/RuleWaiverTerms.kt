package io.github.amichne.kast.protocol.contract

import kotlinx.serialization.Serializable

/**
 * What an answer says about a waiver, so that a reader knows whom to ask. The waiver accepts its calls through the day
 * [expires], a date in UTC such as `2027-03-31`.
 */
@Serializable data class RuleWaiverTerms(val owner: String, val reason: String, val expires: String)

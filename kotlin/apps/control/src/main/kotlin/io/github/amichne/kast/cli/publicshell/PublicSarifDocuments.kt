package io.github.amichne.kast.cli.publicshell

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** The part of SARIF 2.1.0 that `kast rule check --format sarif` writes. The standard names each field. */
@Serializable
internal data class SarifLog(
    @SerialName("\$schema") val schema: String,
    val version: String,
    val runs: List<SarifRun>,
)

@Serializable
internal data class SarifRun(
    val tool: SarifTool,
    /** Its text before the last `/` is the category, so a second rule does not replace the first one in a viewer. */
    val automationDetails: SarifAutomationDetails,
    val invocations: List<SarifInvocation>,
    val originalUriBaseIds: SarifUriBases,
    val columnKind: SarifColumnKind,
    val results: List<SarifResult>,
    val properties: SarifRunProperties,
)

@Serializable internal data class SarifTool(val driver: SarifDriver)

@Serializable
internal data class SarifDriver(val name: String, val informationUri: String, val rules: List<SarifRuleDescriptor>)

@Serializable internal data class SarifAutomationDetails(val id: String)

@Serializable internal data class SarifInvocation(val executionSuccessful: Boolean, val exitCode: Int)

/** The base has no URI, because a report must not name a directory of the machine that wrote it. */
@Serializable internal data class SarifUriBases(@SerialName(SARIF_SOURCE_ROOT) val sourceRoot: SarifUriBase)

@Serializable internal data class SarifUriBase(val description: SarifMessage)

@Serializable
internal enum class SarifColumnKind {
    @SerialName("utf16CodeUnits") UTF16_CODE_UNITS
}

/** The result of the check in the words of Kast, so that a reader of an empty list knows what it means. */
@Serializable internal data class SarifRunProperties(val result: RuleResult)

@Serializable
internal data class SarifRuleDescriptor(
    val id: String,
    val shortDescription: SarifMessage,
    val help: SarifMessage,
    val defaultConfiguration: SarifConfiguration,
)

@Serializable internal data class SarifConfiguration(val level: SarifLevel)

@Serializable
internal enum class SarifLevel {
    @SerialName("error") ERROR,
    @SerialName("note") NOTE,
}

/** A text for a person. In SARIF `{0}` is a placeholder, so each brace of the text itself is written twice. */
@Serializable
internal data class SarifMessage private constructor(val text: String) {
    companion object {
        fun of(text: String): SarifMessage = SarifMessage(text.replace("{", "{{").replace("}", "}}"))
    }
}

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class SarifResult(
    val ruleId: String,
    val ruleIndex: Int,
    val level: SarifLevel,
    val message: SarifMessage,
    /** GitHub shows no result without a location, so each result has one. */
    val locations: List<SarifLocation>,
    /** Present for a result about a file as a whole. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val partialFingerprints: SarifFingerprints? = null,
    /** Present for a call that a waiver accepts. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val suppressions: List<SarifSuppression> = emptyList(),
)

/**
 * What makes a result the same one in the next report. GitHub makes this value from the text of the line when a report
 * has none. Results at one line would then be one alert, and a person who dismisses it would dismiss each of them.
 */
@Serializable internal data class SarifFingerprints(val primaryLocationLineHash: String)

@Serializable
internal data class SarifSuppression(
    val kind: SarifSuppressionKind,
    val status: SarifSuppressionStatus,
    val justification: String,
)

@Serializable
internal enum class SarifSuppressionKind {
    @SerialName("external") EXTERNAL
}

@Serializable
internal enum class SarifSuppressionStatus {
    @SerialName("accepted") ACCEPTED
}

@Serializable internal data class SarifLocation(val physicalLocation: SarifPhysicalLocation)

@Serializable
internal data class SarifPhysicalLocation(val artifactLocation: SarifArtifactLocation, val region: SarifRegion)

/** A file below the workspace root. */
@Serializable internal data class SarifArtifactLocation(val uri: String, val uriBaseId: String = SARIF_SOURCE_ROOT)

@OptIn(ExperimentalSerializationApi::class)
@Serializable
internal data class SarifRegion(
    val startLine: Int,
    /** Counts from 1, where a column of Kast counts from 0. */
    @EncodeDefault(EncodeDefault.Mode.NEVER) val startColumn: Int? = null,
)

internal const val SARIF_SOURCE_ROOT = "%SRCROOT%"

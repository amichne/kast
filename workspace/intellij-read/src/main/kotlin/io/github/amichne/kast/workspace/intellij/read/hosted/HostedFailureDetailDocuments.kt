package io.github.amichne.kast.workspace.intellij.read.hosted

import kotlinx.serialization.Serializable

@Serializable internal class EmptyDetail

@Serializable internal data class CauseDetail(val cause: String)

@Serializable internal data class StageDetail(val stage: String)

/** Read ids of the reads that held the readers; each id matches a read receipt in the Host log. */
@Serializable internal data class ReaderHoldersDetail(val holders: List<String>, val untracedHolders: Int)

@Serializable internal data class ParameterDetail(val cause: String, val parameter: String)

@Serializable internal data class BoundsDetail(val cause: String, val inner: String, val outer: String)

@Serializable internal data class CompatibilityDetail(val stage: String, val field: String)

@Serializable internal data class ObservationDetail(val cause: String, val stage: String)

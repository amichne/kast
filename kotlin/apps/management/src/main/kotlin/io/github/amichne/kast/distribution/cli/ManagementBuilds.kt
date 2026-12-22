package io.github.amichne.kast.distribution.cli

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
internal sealed interface VersionsOutcome {
    @Serializable
    @SerialName("LISTED")
    data class Listed(
        val stable: String,
        val main: List<MainBuildEntry>,
        val preview: List<ProductBuildEntry> = emptyList(),
    ) : VersionsOutcome

    @Serializable @SerialName("REJECTED") data class Rejected(val reason: BuildSelectionFailure) : VersionsOutcome
}

internal fun selectableBuilds(read: (String) -> ReleaseDocumentRead = ::readReleaseDocument): VersionsOutcome {
    val stable =
        when (val result = latestStable(read)) {
            is SelectionAdmission.Admitted -> result.value
            is SelectionAdmission.Rejected -> return VersionsOutcome.Rejected(result.reason)
        }
    return when (val catalog = captureMainCatalog(read)) {
        is SelectionAdmission.Admitted -> VersionsOutcome.Listed(stable.value, emptyList(), catalog.value.products)
        is SelectionAdmission.Rejected -> VersionsOutcome.Rejected(catalog.reason)
    }
}

internal fun printSelectableBuilds(json: Boolean) {
    val outcome = selectableBuilds()
    if (json) println(managementJson.encodeToString(outcome))
    else
        when (outcome) {
            is VersionsOutcome.Listed -> println(selectableBuildLines(outcome).joinToString("\n"))
            is VersionsOutcome.Rejected -> System.err.println("kast: versions: ${outcome.reason}")
        }
    if (outcome is VersionsOutcome.Rejected) kotlin.system.exitProcess(1)
}

@Serializable
internal enum class ProductSelectionPolicy {
    TrackStable,
    TrackMain,
    PinnedBuild,
}

@Serializable
internal data class PublicReleaseMapping(
    val schemaVersion: Int,
    val publicVersion: String,
    val buildRecordSha256: String,
)

private const val DISPLAYED_REVISION_LENGTH = 12

private fun selectableBuildLines(outcome: VersionsOutcome.Listed): List<String> =
    listOf("stable ${outcome.stable}") +
        outcome.preview.map { entry ->
            val prefix = entry.mainRevision.take(DISPLAYED_REVISION_LENGTH)
            val displayed =
                if (outcome.preview.count { it.mainRevision.startsWith(prefix) } == 1) prefix else entry.mainRevision
            "preview $displayed ${entry.record.version} ${entry.record.targets.joinToString(",") { it.target }}"
        }

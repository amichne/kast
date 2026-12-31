package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.baseline.BaselineProduction
import io.github.amichne.kast.kernel.Refinement
import kotlinx.serialization.SerializationException
import kotlinx.serialization.encodeToString

@Suppress("ThrowsCount")
internal fun BaselineInstallation.compose(document: String): WorkspaceBaselineManifest {
    val production =
        try {
            managementJson.decodeFromString<BaselineProduction>(document)
        } catch (_: SerializationException) {
            throw ManagementRejected("baseline-protocol", "invalid production")
        }
    val declared =
        when (gradle) {
            is GradleWrapper.Declared -> gradle
            GradleWrapper.Undeclared -> throw ManagementRejected("baseline", "GRADLE_WRAPPER_REQUIRED")
        }
    val inputs = buildInputDigest(root) ?: throw ManagementRejected("baseline", "BUILD_INPUTS_UNAVAILABLE")
    requirePortableIndex(production, declared)
    val manifest =
        WorkspaceBaselineManifest(
            producer =
                BaselineProducer(
                    kastVersion = product.record.version,
                    kastRevision = product.record.sourceRevision,
                    // The Control runs on the JDK of the installed runtime, which is also the JDK of each Host.
                    javaVersion = Runtime.version().toString(),
                ),
            source = production.source,
            storage = target.storage,
            indexFormat = WorkspaceBaselineManifest.INDEX_FORMAT,
            paths = BaselinePaths(target.storeRoot.toString(), target.gradleHome.toString()),
            gradle = BaselineGradle(declared.version, declared.url),
            buildInputs = inputs.hex,
            blobs = production.blobs,
        )
    // The producer applies the consumer's admission, so it never publishes a manifest that every consumer refuses.
    return when (val admitted = admitBaseline(managementJson.encodeToString(manifest))) {
        is Refinement.Refined -> admitted.value.manifest
        is Refinement.Rejected -> throw ManagementRejected("baseline-protocol", admitted.failure.name)
    }
}

/** The index must be of this machine, hold no private Gradle model, and name only archives that the baseline has. */
@Suppress("ThrowsCount")
private fun BaselineInstallation.requirePortableIndex(
    production: BaselineProduction,
    gradle: GradleWrapper.Declared,
) {
    val index =
        when (val read = readIndexLibraries(root.resolve(production.index))) {
            is Refinement.Rejected -> throw ManagementRejected("baseline-index", read.failure.name)
            is Refinement.Refined -> read.value
        }
    if (index.manifest.target != target) throw ManagementRejected("baseline-index", "OTHER_MACHINE")
    if (index.manifest.source.project != null) throw ManagementRejected("baseline-index", "HOLDS_A_GRADLE_MODEL")
    when (val coverage = libraryCoverage(index.stamps, production.blobs.map { it.kind }, gradle)) {
        LibraryCoverage.Complete -> Unit
        LibraryCoverage.Unrecorded -> throw ManagementRejected("baseline-index", "ARCHIVES_NOT_RECORDED")
        is LibraryCoverage.Missing ->
            throw ManagementRejected(
                "baseline-index",
                "UNCOVERED_ARCHIVES (${coverage.archives.size}); no component holds these indexed files:\n  " +
                    coverage.archives.take(MAXIMUM_NAMED_ARCHIVES).joinToString("\n  "),
            )
    }
}

private const val MAXIMUM_NAMED_ARCHIVES = 10

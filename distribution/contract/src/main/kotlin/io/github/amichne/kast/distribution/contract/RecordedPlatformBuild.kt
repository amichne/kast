package io.github.amichne.kast.distribution.contract

import io.github.amichne.kast.kernel.Refinement

/**
 * Admits the platform build of installed state: a runtime manifest, an assembly record, a selected IDE or a running
 * Host. Every recorded line admits, so an installed product stays readable to upgrade, stop, retire and uninstall it.
 */
fun recordedPlatformLine(build: String): Refinement<RecordedPlatformLine, PlatformBuildFailure> {
    val line =
        platformBuild.matchEntire(build)?.groupValues?.get(1)
            ?: return Refinement.Rejected(PlatformBuildFailure.MALFORMED_BUILD)
    return RecordedPlatformLine.entries.firstOrNull { it.line == line }?.let { Refinement.Refined(it) }
        ?: Refinement.Rejected(PlatformBuildFailure.UNRECORDED_LINE)
}

enum class PlatformBuildFailure {
    MALFORMED_BUILD,
    UNRECORDED_LINE,
}

private val platformBuild = Regex("([0-9]+)\\.[0-9]+(?:\\.[0-9]+)*")

package io.github.amichne.kast.protocol.contract

import io.github.amichne.kast.kernel.Refinement

/**
 * Admits the release line of an IDE that a Host runs in. Only the launch line admits: reviewed platform admission stays
 * separate from exact hosted-contract equality.
 */
fun launchPlatformLine(raw: String): Refinement<LaunchPlatformLine, IdeReleaseLineFailure> =
    LaunchPlatformLine.entries.firstOrNull { it.line == raw }?.let { Refinement.Refined(it) }
        ?: Refinement.Rejected(IdeReleaseLineFailure.UNSUPPORTED)

enum class IdeReleaseLineFailure {
    UNSUPPORTED
}

internal fun admitIdePlatformPair(
    expectedIde: IdeBuildIdentity,
    expectedKotlin: KotlinPluginBuildIdentity,
    observedIde: IdeBuildIdentity,
    observedKotlin: KotlinPluginBuildIdentity,
): Refinement<Unit, IdeHostCompatibilityMismatch> =
    when {
        launchPlatformLine(expectedIde.releaseLine.value) is Refinement.Rejected ||
            launchPlatformLine(observedIde.releaseLine.value) is Refinement.Rejected ->
            Refinement.Rejected(IdeHostCompatibilityMismatch.IdeBuild(expectedIde, observedIde))
        expectedKotlin.releaseLine != expectedIde.releaseLine ->
            Refinement.Rejected(
                IdeHostCompatibilityMismatch.KotlinPluginBuild(
                    KotlinPluginBuildIdentity.forIde(expectedIde),
                    expectedKotlin,
                )
            )
        observedKotlin.releaseLine != observedIde.releaseLine ->
            Refinement.Rejected(
                IdeHostCompatibilityMismatch.KotlinPluginBuild(
                    KotlinPluginBuildIdentity.forIde(observedIde),
                    observedKotlin,
                )
            )
        else -> Refinement.Refined(Unit)
    }

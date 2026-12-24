package io.github.amichne.kast.workspace.intellij.read.hosted

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.IdeHostCompatibilityCandidate
import io.github.amichne.kast.protocol.contract.IdeHostCompatibilityPolicy
import java.util.Properties

/** The compatibility metadata that the shipped plugin packages. */
internal class HostedCompatibility(val candidate: IdeHostCompatibilityCandidate, val policy: IdeHostCompatibilityPolicy)

internal fun packagedHostedCompatibility(): Refinement<HostedCompatibility, HostedQueryFailure> {
    val unavailable = Refinement.Rejected(HostedQueryFailure.Platform(HostedPlatformFailureCause.LINKAGE))
    val metadata = Properties()
    try {
        val input =
            HostedCompatibility::class.java.getResourceAsStream("/kast-hosted-query.properties") ?: return unavailable
        input.use(metadata::load)
    } catch (_: java.io.IOException) {
        return unavailable
    }
    val candidate =
        IdeHostCompatibilityCandidate(
            metadata.getProperty("ideBuild"),
            metadata.getProperty("kotlinBuild"),
            metadata.getProperty("version"),
            "kast.ide-hosted.runtime.v1",
            metadata.getProperty("registryDigest"),
            metadata.getProperty("schemaDigest"),
            emptyList(),
        )
    return when (val policy = IdeHostCompatibilityPolicy.define(candidate)) {
        is Refinement.Refined -> Refinement.Refined(HostedCompatibility(candidate, policy.value))
        is Refinement.Rejected -> unavailable
    }
}

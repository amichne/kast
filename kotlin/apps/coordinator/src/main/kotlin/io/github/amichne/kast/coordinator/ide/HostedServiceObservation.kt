package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.AdmittedIdeHostCompatibility
import io.github.amichne.kast.protocol.contract.HostProvenance
import io.github.amichne.kast.protocol.contract.HostedCompatibilityRequirements
import io.github.amichne.kast.protocol.contract.IdeBuildIdentity
import io.github.amichne.kast.protocol.contract.IdeHostCompatibilityFailure
import io.github.amichne.kast.protocol.contract.KotlinPluginBuildIdentity
import io.github.amichne.kast.protocol.wire.CanonicalHostedContract
import java.util.Properties

sealed interface HostedServiceObservation {
    val root: CanonicalRoot

    data class Compatible(
        override val root: CanonicalRoot,
        val descriptor: HostDescriptor,
        val compatibility: AdmittedIdeHostCompatibility,
    ) : HostedServiceObservation

    data class Incompatible(
        override val root: CanonicalRoot,
        val descriptor: HostDescriptor,
        val compatibilityFailure: IdeHostCompatibilityFailure,
        val provenance: HostProvenance,
    ) : HostedServiceObservation

    data class Unavailable(override val root: CanonicalRoot, val failure: HostFailure) : HostedServiceObservation
}

internal fun requiredHostedCompatibilityPolicy(): Refinement<HostedCompatibilityRequirements, HostFailure> {
    val properties = Properties()
    return try {
        val resource =
            CanonicalHostedContract::class.java.getResourceAsStream("/kast-hosted-platform.properties")
                ?: return Refinement.Rejected(HostFailure.SCHEMA_UNAVAILABLE)
        resource.use(properties::load)
        val ide =
            when (
                val parsed =
                    IdeBuildIdentity.parse(
                        properties.getProperty("ideBuild") ?: return Refinement.Rejected(HostFailure.SCHEMA_UNAVAILABLE)
                    )
            ) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return Refinement.Rejected(HostFailure.SCHEMA_UNAVAILABLE)
            }
        val kotlin =
            when (
                val parsed =
                    KotlinPluginBuildIdentity.parse(
                        properties.getProperty("kotlinPluginBuild")
                            ?: return Refinement.Rejected(HostFailure.SCHEMA_UNAVAILABLE)
                    )
            ) {
                is Refinement.Refined -> parsed.value
                is Refinement.Rejected -> return Refinement.Rejected(HostFailure.SCHEMA_UNAVAILABLE)
            }
        Refinement.Refined(HostedCompatibilityRequirements(ide, kotlin, CanonicalHostedContract.required))
    } catch (_: java.io.IOException) {
        Refinement.Rejected(HostFailure.SCHEMA_UNAVAILABLE)
    }
}

package io.github.amichne.kast.coordinator

import io.github.amichne.kast.distribution.contract.configuration.ConfigurationRejection
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.distribution.managed.InstalledSavedConfigurationIngress
import io.github.amichne.kast.distribution.managed.SavedConfigurationIngress
import io.github.amichne.kast.distribution.managed.SavedConfigurationIngressRejection
import io.github.amichne.kast.kernel.Refinement

internal sealed interface CoordinatorConfigurationIngressRejection {
    class Source(val failure: SavedConfigurationIngressRejection) : CoordinatorConfigurationIngressRejection

    class Configuration(val failure: ConfigurationRejection) : CoordinatorConfigurationIngressRejection
}

internal object InstalledCoordinatorConfigurationIngress {
    fun admit(
        environment: Map<String, String>
    ): Refinement<ResolvedKastConfiguration, CoordinatorConfigurationIngressRejection> {
        val sources =
            when (val read = InstalledSavedConfigurationIngress.load(environment)) {
                is SavedConfigurationIngress.Loaded -> read.sources
                is SavedConfigurationIngress.Rejected ->
                    return Refinement.Rejected(CoordinatorConfigurationIngressRejection.Source(read.rejection))
            }
        return when (val resolution = ResolvedKastConfiguration.resolve(sources)) {
            is Refinement.Refined -> resolution
            is Refinement.Rejected ->
                Refinement.Rejected(CoordinatorConfigurationIngressRejection.Configuration(resolution.failure))
        }
    }
}

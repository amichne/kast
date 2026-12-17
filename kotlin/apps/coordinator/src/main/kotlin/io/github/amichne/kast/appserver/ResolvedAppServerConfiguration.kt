package io.github.amichne.kast.appserver

import io.github.amichne.kast.distribution.contract.configuration.ConfigurationRejection
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.distribution.managed.InstalledSavedConfigurationIngress
import io.github.amichne.kast.distribution.managed.SavedConfigurationIngress
import io.github.amichne.kast.distribution.managed.SavedConfigurationIngressRejection
import io.github.amichne.kast.kernel.Refinement

internal sealed interface BrokerConfigurationIngressRejection {
    class Source(val failure: SavedConfigurationIngressRejection) : BrokerConfigurationIngressRejection

    class Configuration(val failure: ConfigurationRejection) : BrokerConfigurationIngressRejection
}

internal object InstalledBrokerConfigurationIngress {
    fun admit(
        environment: Map<String, String>
    ): Refinement<ResolvedKastConfiguration, BrokerConfigurationIngressRejection> {
        val sources =
            when (val read = InstalledSavedConfigurationIngress.load(environment)) {
                is SavedConfigurationIngress.Loaded -> read.sources
                is SavedConfigurationIngress.Rejected ->
                    return Refinement.Rejected(BrokerConfigurationIngressRejection.Source(read.rejection))
            }
        return when (val resolution = ResolvedKastConfiguration.resolve(sources)) {
            is Refinement.Refined -> resolution
            is Refinement.Rejected ->
                Refinement.Rejected(BrokerConfigurationIngressRejection.Configuration(resolution.failure))
        }
    }
}

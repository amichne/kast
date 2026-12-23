package io.github.amichne.kast.distribution.contract.configuration

/** Fixed installation policies. Standalone script projections are checked against the generated catalogue. */
object InstallationOperationalLimits {
    const val downloadRetries: Long = 5
    const val downloadRetryDelayMillis: Long = 2_000

    val declarations: List<ConfigurationOperationalLimit> =
        listOf(
            limit(
                "installation.download.retries",
                downloadRetries,
                ConfigurationUnit.COUNT,
                "downloadRetries",
            ),
            limit(
                "installation.download.retry_delay",
                downloadRetryDelayMillis,
                ConfigurationUnit.MILLISECONDS,
                "downloadRetryDelayMillis",
            ),
        )

    private fun limit(key: String, value: Long, unit: ConfigurationUnit, member: String) =
        ConfigurationOperationalLimit(
            key,
            ":distribution:contract",
            value,
            unit,
            ConfigurationScope.INSTALLATION,
            "InstallationOperationalLimits.$member; standalone projections verified by configuration_ingress.py",
        )
}

package io.github.amichne.kast.distribution.contract.configuration

/**
 * A removed setting that an earlier Kast accepted in a saved file. An upgrade keeps that file, so its assignment has no
 * effect at the named [sources]. At any other source, and for any other unknown name, resolution rejects the input.
 */
internal enum class UpgradedSavedSetting(val key: String, private val sources: Set<ConfigurationSource>) {
    APP_SERVER_PUBLIC_ENDPOINT("KAST_APP_SERVER_PUBLIC_ENDPOINT", INSTALLATION_FILE),
    REAL_CODEX_EXECUTABLE("KAST_REAL_CODEX_EXECUTABLE", INSTALLATION_FILE),
    CODEX_DESKTOP_EXECUTABLE("KAST_CODEX_DESKTOP_EXECUTABLE", INSTALLATION_FILE),
    CODEX_EXECUTABLE("CODEX_EXECUTABLE", INSTALLATION_FILE),
    CODEX_HOME("CODEX_HOME", INSTALLATION_FILE),
    READ_HOST_FILE_CHARACTERS("KAST_READ_HOST_FILE_CHARACTERS", SAVED_FILES),
    READ_HOST_CLASS_CANDIDATES("KAST_READ_HOST_CLASS_CANDIDATES", SAVED_FILES),
    READ_PROVIDER_OUTPUT_BYTES("KAST_READ_PROVIDER_OUTPUT_BYTES", SAVED_FILES),
    READ_PROVIDER_INVOCATION_MILLIS("KAST_READ_PROVIDER_INVOCATION_MILLIS", SAVED_FILES),
    READ_PROVIDER_GRAPH_INVOCATION_MILLIS("KAST_READ_PROVIDER_GRAPH_INVOCATION_MILLIS", SAVED_FILES),
    READ_PROCESS_INPUT_BYTES("KAST_READ_PROCESS_INPUT_BYTES", SAVED_FILES),
    READ_PROCESS_OUTPUT_BYTES("KAST_READ_PROCESS_OUTPUT_BYTES", SAVED_FILES),
    READ_PROCESS_TIMEOUT_MILLIS("KAST_READ_PROCESS_TIMEOUT_MILLIS", SAVED_FILES);

    companion object {
        fun ignores(key: String, source: ConfigurationSource): Boolean = entries.any {
            it.key == key && source in it.sources
        }
    }
}

private val INSTALLATION_FILE = setOf(ConfigurationSource.SAVED_INSTALLATION)
private val SAVED_FILES = setOf(ConfigurationSource.SAVED_INSTALLATION, ConfigurationSource.SAVED_WORKSPACE)

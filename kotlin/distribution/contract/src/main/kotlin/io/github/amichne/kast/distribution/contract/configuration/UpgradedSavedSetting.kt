package io.github.amichne.kast.distribution.contract.configuration

/**
 * A removed setting that Kast 0.55.2 accepted in the installation's saved settings. An upgrade keeps that file, so its
 * assignment has no effect here. At any other source, and for any other unknown name, resolution rejects the input.
 */
internal enum class UpgradedSavedSetting(val key: String) {
    APP_SERVER_PUBLIC_ENDPOINT("KAST_APP_SERVER_PUBLIC_ENDPOINT"),
    REAL_CODEX_EXECUTABLE("KAST_REAL_CODEX_EXECUTABLE"),
    CODEX_DESKTOP_EXECUTABLE("KAST_CODEX_DESKTOP_EXECUTABLE"),
    CODEX_EXECUTABLE("CODEX_EXECUTABLE"),
    CODEX_HOME("CODEX_HOME"),
}

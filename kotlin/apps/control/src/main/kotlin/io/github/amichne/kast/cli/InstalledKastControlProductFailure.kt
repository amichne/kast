package io.github.amichne.kast.cli

import kotlinx.serialization.Serializable

/** Why the installation that holds this Control could not be located. */
@Serializable
internal enum class InstalledKastControlProductFailure {
    NATIVE_EXECUTABLE_UNAVAILABLE,
    NATIVE_LAYOUT_INVALID,
    CODE_SOURCE_UNAVAILABLE,
    CODE_SOURCE_INVALID,
    LIBRARY_DIRECTORY_INVALID,
    PRODUCT_ROOT_UNAVAILABLE,
    RESOURCE_DIRECTORY_UNAVAILABLE,
    KAST_EXECUTABLE_UNAVAILABLE,
}

package io.github.amichne.kast.cli

import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.net.URISyntaxException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Every Control entry runs on the JVM from `<installation>/lib`, so the code source locates the installation. */
internal fun discoverInstalledControlRoot(): Refinement<InstallationLayout, InstalledKastControlProductFailure> =
    jvmControlRoot()

internal fun admitNativeControlRoot(
    executable: Path
): Refinement<InstallationLayout, InstalledKastControlProductFailure> =
    if (
        !executable.isAbsolute ||
            executable.normalize() != executable ||
            !executable.endsWith(InstallationLayout.Relative.MANAGEMENT_EXECUTABLE.asPath())
    )
        Refinement.Rejected(InstalledKastControlProductFailure.NATIVE_LAYOUT_INVALID)
    else
        when (
            val layout = InstallationLayout.containing(executable, InstallationLayout.Relative.MANAGEMENT_EXECUTABLE)
        ) {
            null -> Refinement.Rejected(InstalledKastControlProductFailure.NATIVE_LAYOUT_INVALID)
            else -> Refinement.Refined(layout)
        }

private fun jvmControlRoot(): Refinement<InstallationLayout, InstalledKastControlProductFailure> =
    try {
        when (val location = InstalledKastControlProductFailure::class.java.protectionDomain.codeSource?.location) {
            null -> Refinement.Rejected(InstalledKastControlProductFailure.CODE_SOURCE_UNAVAILABLE)
            else -> admitJvmControlRoot(Path.of(location.toURI()).toRealPath())
        }
    } catch (_: IOException) {
        Refinement.Rejected(InstalledKastControlProductFailure.CODE_SOURCE_UNAVAILABLE)
    } catch (_: URISyntaxException) {
        Refinement.Rejected(InstalledKastControlProductFailure.CODE_SOURCE_INVALID)
    }

private fun admitJvmControlRoot(codeSource: Path): Refinement<InstallationLayout, InstalledKastControlProductFailure> {
    val libraries = codeSource.parent
    return if (libraries == null || libraries.fileName.toString() != InstallationLayout.Relative.LIBRARIES.value)
        Refinement.Rejected(InstalledKastControlProductFailure.LIBRARY_DIRECTORY_INVALID)
    else
        when (
            val layout =
                InstallationLayout.containing(
                    codeSource,
                    InstallationLayout.Relative.library(codeSource.fileName.toString()),
                )
        ) {
            null -> Refinement.Rejected(InstalledKastControlProductFailure.PRODUCT_ROOT_UNAVAILABLE)
            else -> Refinement.Refined(layout)
        }
}

/** The regular, executable `kast` of the installation that this process runs from. */
internal fun installedKastExecutable(): Refinement<Path, InstalledKastControlProductFailure> =
    when (val location = discoverInstalledControlRoot()) {
        is Refinement.Rejected -> location
        is Refinement.Refined ->
            if (!Files.isDirectory(location.value.payload.share))
                Refinement.Rejected(InstalledKastControlProductFailure.RESOURCE_DIRECTORY_UNAVAILABLE)
            else admittedExecutable(location.value.payload.kast)
    }

private fun admittedExecutable(path: Path): Refinement<Path, InstalledKastControlProductFailure> {
    val unavailable = Refinement.Rejected(InstalledKastControlProductFailure.KAST_EXECUTABLE_UNAVAILABLE)
    if (Files.isSymbolicLink(path)) return unavailable
    val physical =
        try {
            path.toRealPath()
        } catch (_: IOException) {
            return unavailable
        } catch (_: SecurityException) {
            return unavailable
        }
    return if (Files.isRegularFile(physical, LinkOption.NOFOLLOW_LINKS) && Files.isExecutable(physical))
        Refinement.Refined(physical)
    else unavailable
}

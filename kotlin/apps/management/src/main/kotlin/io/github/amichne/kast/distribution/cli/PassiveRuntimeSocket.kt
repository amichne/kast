package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.configuration.ResolvedKastConfiguration
import io.github.amichne.kast.distribution.contract.configuration.SavedConfigurationDocument
import io.github.amichne.kast.distribution.managed.endpoint.MAXIMUM_UNIX_SOCKET_PATH_BYTES
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.security.MessageDigest

/** Passive management reads the installation's saved configuration so damaged evidence is never hidden. */
internal fun runtimeConfiguration(installation: Path): Refinement<Unit, RuntimeObservationFailure> {
    val configuration = InstallationLayout.of(installation).configuration.environment
    val bytes =
        if (Files.notExists(configuration, NOFOLLOW_LINKS)) byteArrayOf()
        else
            readBoundedFile(configuration, SavedConfigurationDocument.MAXIMUM_BYTES.toLong())?.toByteArray()
                ?: return Refinement.Rejected(RuntimeObservationFailure.CONFIGURATION_UNAVAILABLE)
    val saved =
        when (val admitted = SavedConfigurationDocument.parse(bytes)) {
            is Refinement.Refined -> admitted.value
            is Refinement.Rejected -> return Refinement.Rejected(RuntimeObservationFailure.CONFIGURATION_REJECTED)
        }
    return when (ResolvedKastConfiguration.resolve(saved.configurationSources(emptyMap()))) {
        is Refinement.Refined -> Refinement.Refined(Unit)
        is Refinement.Rejected -> Refinement.Rejected(RuntimeObservationFailure.CONFIGURATION_REJECTED)
    }
}

internal fun privateRuntimeSocket(installation: Path): Refinement<Path, RuntimeObservationFailure> {
    val physical = InstallationLayout.of(installation).state.run.coordinatorSocket
    if (physical.toString().toByteArray().size <= MAXIMUM_UNIX_SOCKET_PATH_BYTES) return Refinement.Refined(physical)
    val directory = physical.parent
    val hash =
        MessageDigest.getInstance("SHA-256")
            .digest(directory.toString().toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(32)
    val alias = Path.of("/tmp/kast-uds-$hash")
    return try {
        if (Files.isSymbolicLink(alias) && Files.readSymbolicLink(alias) == directory)
            Refinement.Refined(alias.resolve("c.sock"))
        else Refinement.Rejected(RuntimeObservationFailure.SOCKET_UNAVAILABLE)
    } catch (_: Exception) {
        Refinement.Rejected(RuntimeObservationFailure.SOCKET_UNAVAILABLE)
    }
}

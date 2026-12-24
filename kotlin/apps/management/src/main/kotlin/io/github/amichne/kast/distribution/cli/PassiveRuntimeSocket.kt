package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.managed.endpoint.MAXIMUM_UNIX_SOCKET_PATH_BYTES
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path
import java.security.MessageDigest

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

package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.kernel.ReadLimitParameter
import io.github.amichne.kast.kernel.ReadLimits
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

internal const val HOST_SOCKET = "host.sock"

/** The descriptor of a Host that belongs to the owner of [home]. */
internal fun hostDescriptor(
    home: Path,
    limits: ReadLimits,
    directory: Path,
    root: CanonicalRoot,
): Refinement<HostDescriptor, HostFailure> {
    if (!Files.exists(directory, NOFOLLOW_LINKS)) return Refinement.Rejected(HostFailure.HOST_UNAVAILABLE)
    if (
        directory.toRealPath() != directory ||
            Files.getOwner(directory) != Files.getOwner(home) ||
            Files.getPosixFilePermissions(directory) != PosixFilePermissions.fromString("rwx------")
    ) {
        return Refinement.Rejected(HostFailure.DESCRIPTOR_REJECTED)
    }
    val descriptor = directory.resolve("endpoint.json")
    if (!Files.exists(descriptor, NOFOLLOW_LINKS)) return Refinement.Rejected(HostFailure.HOST_UNAVAILABLE)
    if (!Files.isRegularFile(descriptor, NOFOLLOW_LINKS)) return Refinement.Rejected(HostFailure.DESCRIPTOR_REJECTED)
    val metadata =
        Files.newInputStream(descriptor, NOFOLLOW_LINKS).use {
            it.readNBytes(limits[ReadLimitParameter.HOST_DESCRIPTOR_BYTES].value + 1)
        }
    if (metadata.size > limits[ReadLimitParameter.HOST_DESCRIPTOR_BYTES].value) {
        return Refinement.Rejected(HostFailure.DESCRIPTOR_REJECTED)
    }
    return HostDocuments.descriptor(metadata, root, directory.resolve(HOST_SOCKET))
}

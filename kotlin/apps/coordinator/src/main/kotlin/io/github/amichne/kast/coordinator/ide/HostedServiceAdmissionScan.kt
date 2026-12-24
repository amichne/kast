package io.github.amichne.kast.coordinator.ide

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions

internal fun readHostedOwner(
    home: Path,
    entry: Path,
): Refinement<RecordedHostedEndpointOwner, HostFailure> {
    val rejected = Refinement.Rejected(HostFailure.DESCRIPTOR_REJECTED)
    val descriptor = entry.resolve("endpoint.json")
    if (!Files.isDirectory(entry, NOFOLLOW_LINKS) || entry.toRealPath() != entry) return rejected
    if (
        Files.getOwner(entry) != Files.getOwner(home) ||
            Files.getPosixFilePermissions(entry) != PosixFilePermissions.fromString("rwx------")
    )
        return rejected
    if (!Files.isRegularFile(descriptor, NOFOLLOW_LINKS) || Files.getOwner(descriptor) != Files.getOwner(home))
        return rejected
    val bytes =
        Files.newInputStream(descriptor, NOFOLLOW_LINKS).use { it.readNBytes(MAXIMUM_HOST_DESCRIPTOR_BYTES + 1) }
    if (bytes.size > MAXIMUM_HOST_DESCRIPTOR_BYTES) return rejected
    return HostDocuments.recordedOwner(bytes)
}

private const val MAXIMUM_HOST_DESCRIPTOR_BYTES = 16_384

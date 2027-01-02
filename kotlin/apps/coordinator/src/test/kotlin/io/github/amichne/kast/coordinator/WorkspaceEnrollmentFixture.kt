package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.core.CanonicalWorkspaceDirectory
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

/** Enrolls the canonical form of [root]. A path without one is rejected, as at the public boundary. */
internal fun WorkspaceEnrollmentStore.enroll(
    root: Path
): Refinement<WorkspaceRegistrationAcknowledgement, EnrollmentFailure> {
    val canonical =
        try {
            root.takeIf(Path::isAbsolute)?.toRealPath()?.let(CanonicalWorkspaceDirectory::admit)
        } catch (_: java.io.IOException) {
            null
        } ?: return Refinement.Rejected(EnrollmentFailure.PATH_REJECTED)
    return enroll(canonical)
}

package io.github.amichne.kast.coordinator.provider

import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

internal enum class CoordinatorExecutableFailure {
    UNAVAILABLE
}

@JvmInline
internal value class CoordinatorExecutable private constructor(val path: Path) {
    companion object {
        internal fun admit(candidate: Path): Refinement<CoordinatorExecutable, CoordinatorExecutableFailure> =
            try {
                val canonical = candidate.toRealPath()
                if (Files.isRegularFile(canonical, LinkOption.NOFOLLOW_LINKS) && Files.isExecutable(canonical)) {
                    Refinement.Refined(CoordinatorExecutable(canonical))
                } else {
                    Refinement.Rejected(CoordinatorExecutableFailure.UNAVAILABLE)
                }
            } catch (_: IOException) {
                Refinement.Rejected(CoordinatorExecutableFailure.UNAVAILABLE)
            } catch (_: SecurityException) {
                Refinement.Rejected(CoordinatorExecutableFailure.UNAVAILABLE)
            }
    }
}

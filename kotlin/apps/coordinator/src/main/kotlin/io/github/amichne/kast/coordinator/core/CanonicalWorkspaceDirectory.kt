package io.github.amichne.kast.coordinator.core

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

@JvmInline
internal value class CanonicalWorkspaceDirectory private constructor(val path: Path) {
    companion object {
        internal fun admit(candidate: Path): CanonicalWorkspaceDirectory? =
            try {
                candidate
                    .toRealPath()
                    .takeIf { canonical ->
                        canonical == candidate && Files.isDirectory(canonical, LinkOption.NOFOLLOW_LINKS)
                    }
                    ?.let(::CanonicalWorkspaceDirectory)
            } catch (_: IOException) {
                null
            } catch (_: SecurityException) {
                null
            }
    }
}

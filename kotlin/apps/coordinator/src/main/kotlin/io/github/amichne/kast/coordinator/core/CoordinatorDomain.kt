package io.github.amichne.kast.coordinator.core

import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

@JvmInline
internal value class CoordinatorThreadId private constructor(val value: String) {
    companion object {
        internal fun admit(raw: String): CoordinatorThreadId? = raw.admittedProtocolId()?.let(::CoordinatorThreadId)
    }
}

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

private fun String.admittedProtocolId(): String? = takeIf {
    it.isNotBlank() && it.length <= 512 && it.none { character -> character == '\u0000' }
}

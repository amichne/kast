package io.github.amichne.kast.distribution.managed.endpoint

import io.github.amichne.kast.distribution.contract.InstallationLayout
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
import java.nio.file.attribute.PosixFilePermissions

/** Passive comparison only. Even a match needs a proven exit and an exclusive lease before retirement. */
enum class CoordinatorSocketEvidence {
    ABSENT,
    MATCH,
    MISMATCH,
    UNRECORDED,
    UNVERIFIED;

    companion object {
        fun observe(installation: Path, recordedKey: String?): CoordinatorSocketEvidence =
            try {
                val socket = InstallationLayout.of(installation).state.run.coordinatorSocket
                if (Files.notExists(socket, NOFOLLOW_LINKS)) ABSENT else compare(installation, socket, recordedKey)
            } catch (_: IOException) {
                UNVERIFIED
            } catch (_: SecurityException) {
                UNVERIFIED
            } catch (_: UnsupportedOperationException) {
                UNVERIFIED
            }

        private fun compare(installation: Path, socket: Path, recordedKey: String?): CoordinatorSocketEvidence {
            val owner = Files.getOwner(installation, NOFOLLOW_LINKS)
            val parent = socket.parent
            if (
                parent.toRealPath() != parent ||
                    Files.getOwner(parent, NOFOLLOW_LINKS) != owner ||
                    Files.getPosixFilePermissions(parent, NOFOLLOW_LINKS) != privateDirectory ||
                    Files.getOwner(socket, NOFOLLOW_LINKS) != owner ||
                    Files.getPosixFilePermissions(socket, NOFOLLOW_LINKS) != privateFile
            )
                return UNVERIFIED
            val mode = Files.getAttribute(socket, "unix:mode", NOFOLLOW_LINKS) as Int
            val attributes = Files.readAttributes(socket, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
            if (!attributes.isOther || mode and FILE_TYPE_MASK != SOCKET_TYPE) return UNVERIFIED
            val key = attributes.fileKey()?.toString() ?: return UNVERIFIED
            return when (recordedKey) {
                null -> UNRECORDED
                key -> MATCH
                else -> MISMATCH
            }
        }

        private val privateDirectory = PosixFilePermissions.fromString("rwx------")
        private val privateFile = PosixFilePermissions.fromString("rw-------")
        private const val FILE_TYPE_MASK = 0xF000
        private const val SOCKET_TYPE = 0xC000
    }
}

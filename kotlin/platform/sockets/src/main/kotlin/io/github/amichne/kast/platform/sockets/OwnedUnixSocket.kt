package io.github.amichne.kast.platform.sockets

import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

enum class SocketIdentityFailure {
    UNPROVEN
}

/** Only the coordinator peer record has a serialized file key. */
class SocketPeerKey internal constructor(private val identity: Any) {
    fun encodeForPeer(): String = identity.toString()
}

/** A captured entry, never a path supplied again at retirement. */
class OwnedUnixSocket private constructor(private val path: Path, private val fileKey: Any) {
    fun currentFileKey(): Refinement<SocketPeerKey, SocketIdentityFailure> =
        if (matchesCurrent()) Refinement.Refined(SocketPeerKey(fileKey))
        else Refinement.Rejected(SocketIdentityFailure.UNPROVEN)

    fun matchesCurrent(): Boolean = socketFileKey(path) == fileKey

    fun retire() {
        try {
            // The child may have already removed its socket. Never follow a link for deletion.
            if (matchesCurrent()) Files.deleteIfExists(path)
        } catch (_: IOException) {
            return
        } catch (_: SecurityException) {
            return
        }
    }

    companion object {
        fun capture(path: Path): Refinement<OwnedUnixSocket, SocketIdentityFailure> {
            if (!path.isAbsoluteAndNormalized()) return unproven()
            val key = socketFileKey(path) ?: return unproven()
            return Refinement.Refined(OwnedUnixSocket(path, key))
        }

        private fun unproven() = Refinement.Rejected(SocketIdentityFailure.UNPROVEN)
    }
}

// POSIX S_IFMT and S_IFSOCK. BasicFileAttributes.isOther also accepts devices and FIFOs.
private const val FILE_TYPE_MASK = 0xf000
private const val UNIX_SOCKET = 0xc000

/** Both observations must come from the same no-follow stat. */
internal fun socketFileKey(path: Path): Any? =
    try {
        val observed = Files.readAttributes(path, "unix:mode,fileKey", NOFOLLOW_LINKS)
        val mode = observed["mode"] as? Int ?: return null
        if (mode and FILE_TYPE_MASK == UNIX_SOCKET) observed["fileKey"] else null
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    } catch (_: UnsupportedOperationException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }

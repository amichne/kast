package io.github.amichne.kast.platform.sockets

import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes

enum class SocketIdentityFailure {
    UNPROVEN
}

/** Only the coordinator peer record has a serialized file key. */
class SocketPeerKey internal constructor(private val identity: Any) {
    fun encodeForPeer(): String = identity.toString()
}

/** A captured entry, never a path supplied again at retirement. */
class OwnedUnixSocket
private constructor(
    private val path: Path,
    private val fileKey: Any,
    private val aliasTarget: SocketTarget? = null,
) {
    fun currentFileKey(): Refinement<SocketPeerKey, SocketIdentityFailure> =
        if (matchesCurrent()) Refinement.Refined(SocketPeerKey(fileKey))
        else Refinement.Rejected(SocketIdentityFailure.UNPROVEN)

    fun matchesCurrent(): Boolean =
        try {
            when (val target = aliasTarget) {
                null -> socketFileKey(path) == fileKey
                else ->
                    aliasMatches(target) &&
                        path.toRealPath() == target.path &&
                        socketFileKey(target.path) == target.fileKey
            }
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }

    private fun aliasMatches(target: SocketTarget): Boolean {
        val current = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        return current.isSymbolicLink &&
            current.fileKey() == fileKey &&
            Files.readSymbolicLink(path) == target.linkTarget
    }

    fun retire() {
        try {
            // The child may have already removed its socket. Never follow a link for deletion.
            val same =
                when (val target = aliasTarget) {
                    null -> socketFileKey(path) == fileKey
                    else ->
                        aliasMatches(target) &&
                            (Files.notExists(target.path, NOFOLLOW_LINKS) ||
                                (path.toRealPath() == target.path && socketFileKey(target.path) == target.fileKey))
                }
            if (same) Files.deleteIfExists(path)
        } catch (_: IOException) {
            return
        } catch (_: SecurityException) {
            return
        }
    }

    companion object {
        fun capturePublishedAlias(
            alias: Path,
            processPid: Long,
            timeoutMillis: Long,
        ): Refinement<OwnedUnixSocket, SocketIdentityFailure> =
            try {
                if (!alias.isAbsoluteAndNormalized()) return unproven()
                val attributes = Files.readAttributes(alias, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
                if (!attributes.isSymbolicLink) return unproven()
                val aliasKey = attributes.fileKey() ?: return unproven()
                val linkTarget = Files.readSymbolicLink(alias)
                val target = alias.toRealPath()
                val targetKey = socketFileKey(target) ?: return unproven()
                if (!ProcessUnixSocketOwnership.holds(processPid, target, timeoutMillis)) return unproven()
                val owned = OwnedUnixSocket(alias, aliasKey, SocketTarget(target, targetKey, linkTarget))
                if (owned.matchesCurrent()) Refinement.Refined(owned) else unproven()
            } catch (_: IOException) {
                unproven()
            } catch (_: SecurityException) {
                unproven()
            } catch (_: UnsupportedOperationException) {
                unproven()
            }

        fun capture(path: Path): Refinement<OwnedUnixSocket, SocketIdentityFailure> {
            if (!path.isAbsoluteAndNormalized()) return unproven()
            val key = socketFileKey(path) ?: return unproven()
            return Refinement.Refined(OwnedUnixSocket(path, key))
        }

        private fun unproven() = Refinement.Rejected(SocketIdentityFailure.UNPROVEN)
    }

    private data class SocketTarget(val path: Path, val fileKey: Any, val linkTarget: Path)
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

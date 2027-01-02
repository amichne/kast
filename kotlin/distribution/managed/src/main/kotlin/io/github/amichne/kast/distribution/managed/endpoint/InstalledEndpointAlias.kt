package io.github.amichne.kast.distribution.managed.endpoint

import com.sun.security.auth.module.UnixSystem
import io.github.amichne.kast.kernel.Validation
import java.io.IOException
import java.nio.charset.StandardCharsets
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.HexFormat
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

enum class InstalledEndpointAliasFailure {
    PHYSICAL_DIRECTORY_REJECTED,
    ALIAS_REJECTED,
    RECEIPT_REJECTED,
    FILESYSTEM_REJECTED,
}

@Serializable internal data class EndpointFileIdentity(val device: Long, val inode: Long, val owner: Long)

@Serializable
internal data class EndpointAliasDocument(
    val schemaVersion: Int,
    val alias: String,
    val target: String,
    val aliasIdentity: EndpointFileIdentity,
    val targetIdentity: EndpointFileIdentity,
)

/** An exact kernel identity receipt; callers retain it rather than trusting a symlink again. */
class InstalledEndpointAliasReceipt
private constructor(
    val alias: Path,
    val physicalDirectory: Path,
    private val aliasIdentity: EndpointFileIdentity,
    private val targetIdentity: EndpointFileIdentity,
) {
    fun validate(): Validation<InstalledEndpointAliasReceipt, InstalledEndpointAliasFailure> =
        try {
            if (
                !InstalledEndpointAliases.matches(alias, physicalDirectory) ||
                    physicalDirectory.fileName.toString() != "run" ||
                    physicalDirectory.parent.fileName.toString() != "state" ||
                    InstalledEndpointAliases.physicalDirectoryIdentity(physicalDirectory) != targetIdentity ||
                    !Files.isSymbolicLink(alias) ||
                    Files.readSymbolicLink(alias) != physicalDirectory ||
                    InstalledEndpointAliases.identity(alias) != aliasIdentity ||
                    aliasIdentity.owner != targetIdentity.owner
            )
                Validation.rejected(InstalledEndpointAliasFailure.ALIAS_REJECTED)
            else Validation.validated(this)
        } catch (_: IOException) {
            Validation.rejected(InstalledEndpointAliasFailure.FILESYSTEM_REJECTED)
        } catch (_: SecurityException) {
            Validation.rejected(InstalledEndpointAliasFailure.FILESYSTEM_REJECTED)
        }

    companion object {
        internal fun capture(
            alias: Path,
            physicalDirectory: Path,
        ): Validation<InstalledEndpointAliasReceipt, InstalledEndpointAliasFailure> =
            try {
                val physical =
                    InstalledEndpointAliases.physicalDirectoryIdentity(physicalDirectory)
                        ?: return Validation.rejected(InstalledEndpointAliasFailure.PHYSICAL_DIRECTORY_REJECTED)
                val link =
                    InstalledEndpointAliases.identity(alias)
                        ?: return Validation.rejected(InstalledEndpointAliasFailure.ALIAS_REJECTED)
                InstalledEndpointAliasReceipt(alias, physicalDirectory, link, physical).validate()
            } catch (_: IOException) {
                Validation.rejected(InstalledEndpointAliasFailure.FILESYSTEM_REJECTED)
            } catch (_: SecurityException) {
                Validation.rejected(InstalledEndpointAliasFailure.FILESYSTEM_REJECTED)
            }

        internal fun read(
            document: EndpointAliasDocument
        ): Validation<InstalledEndpointAliasReceipt, InstalledEndpointAliasFailure> =
            InstalledEndpointAliasReceipt(
                    Path.of(document.alias),
                    Path.of(document.target),
                    document.aliasIdentity,
                    document.targetIdentity,
                )
                .validate()
    }

    internal fun document(): String =
        Json.encodeToString(
            EndpointAliasDocument(
                1,
                alias.toString(),
                physicalDirectory.toString(),
                aliasIdentity,
                targetIdentity,
            )
        )
}

/**
 * The longest Unix socket path, in bytes, that every Control process can bind. macOS reserves 104 bytes for `sun_path`;
 * the JDK keeps one for the terminator and rejects a path of 103 bytes. A longer socket uses an alias.
 */
const val MAXIMUM_UNIX_SOCKET_PATH_BYTES = 102

/** Only this reserved, deterministic alias namespace admits noncanonical socket parents. */
object InstalledEndpointAliases {
    /** The alias namespace, published so the Control executable selects the same alias without a JVM. */
    const val DIRECTORY = "/tmp"
    const val PREFIX = "kast-uds-"
    const val DIGEST_CHARACTERS = 32
    private val root = Path.of(DIRECTORY)
    private const val RECEIPT = "endpoint-alias.json"
    private val privateDirectory = PosixFilePermissions.fromString("rwx------")
    private val privateFile = PosixFilePermissions.fromString("rw-------")

    fun transportPath(physicalSocket: Path): Path =
        if (physicalSocket.toString().toByteArray(StandardCharsets.UTF_8).size <= MAXIMUM_UNIX_SOCKET_PATH_BYTES)
            physicalSocket
        else aliasFor(physicalSocket.parent).resolve(physicalSocket.fileName)

    private fun aliasFor(directory: Path): Path =
        root.resolve(
            PREFIX +
                HexFormat.of()
                    .formatHex(
                        MessageDigest.getInstance("SHA-256")
                            .digest(directory.toString().toByteArray(StandardCharsets.UTF_8))
                    )
                    .take(DIGEST_CHARACTERS)
        )

    internal fun matches(alias: Path, directory: Path): Boolean = alias == aliasFor(directory)

    fun isReservedSocket(path: Path): Boolean =
        path.parent?.parent == root &&
            path.parent.fileName.toString().matches(Regex("kast-uds-[a-f0-9]{32}")) &&
            (path.fileName.toString() in setOf("c.sock", "u.sock") ||
                path.fileName.toString().matches(Regex("kast-(?:[a-f0-9]{24}|[A-Za-z0-9_-]{43})\\.sock")))

    /**
     * Gives the alias of a private run directory, with a receipt for the identities that it has now.
     *
     * A receipt is stale when the home was made again, when `/tmp` was emptied, or when a mount got another device
     * number. The link itself is the proof then: the current user owns it and it names exactly this directory. A link
     * of another user, or one with another target, stays refused.
     */
    fun prepare(directory: Path): Validation<InstalledEndpointAliasReceipt, InstalledEndpointAliasFailure> =
        try {
            val physical = physicalDirectoryIdentity(directory)
            if (
                physical == null ||
                    directory.fileName.toString() != "run" ||
                    directory.parent.fileName.toString() != "state"
            )
                return Validation.rejected(InstalledEndpointAliasFailure.PHYSICAL_DIRECTORY_REJECTED)
            val alias = aliasFor(directory)
            val origin =
                try {
                    Files.createSymbolicLink(alias, directory)
                    AliasOrigin.CREATED
                } catch (_: FileAlreadyExistsException) {
                    AliasOrigin.FOUND
                }
            when (origin) {
                AliasOrigin.CREATED -> Unit
                AliasOrigin.FOUND -> {
                    val observed = observe(alias.resolve("c.sock"))
                    if (observed is Validation.Validated) return observed
                    if (!ownedLink(alias, directory, physical))
                        return Validation.rejected(InstalledEndpointAliasFailure.ALIAS_REJECTED)
                }
            }
            when (val captured = InstalledEndpointAliasReceipt.capture(alias, directory)) {
                is Validation.Rejected -> captured
                is Validation.Validated -> publish(captured.value, directory.resolve(RECEIPT), origin)
            }
        } catch (_: IOException) {
            Validation.rejected(InstalledEndpointAliasFailure.FILESYSTEM_REJECTED)
        } catch (_: SecurityException) {
            Validation.rejected(InstalledEndpointAliasFailure.FILESYSTEM_REJECTED)
        }

    private enum class AliasOrigin {
        CREATED,

        /** An earlier run of this home made it, so a failure here leaves it. */
        FOUND,
    }

    private fun ownedLink(alias: Path, directory: Path, physical: EndpointFileIdentity): Boolean =
        Files.isSymbolicLink(alias) &&
            identity(alias)?.owner == physical.owner &&
            Files.readSymbolicLink(alias) == directory

    /** The private directory holds only receipts of its owner, so a stale one is replaced. */
    private fun publish(
        admitted: InstalledEndpointAliasReceipt,
        receipt: Path,
        origin: AliasOrigin,
    ): Validation<InstalledEndpointAliasReceipt, InstalledEndpointAliasFailure> =
        try {
            Files.deleteIfExists(receipt)
            Files.writeString(receipt, admitted.document(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)
            Files.setPosixFilePermissions(receipt, privateFile)
            Validation.validated(admitted)
        } catch (_: IOException) {
            when (origin) {
                // Delete only the exact alias created here, never a replacement or its target.
                AliasOrigin.CREATED -> if (admitted.validate() is Validation.Validated) Files.delete(admitted.alias)
                AliasOrigin.FOUND -> Unit
            }
            Validation.rejected(InstalledEndpointAliasFailure.RECEIPT_REJECTED)
        }

    fun observe(socket: Path): Validation<InstalledEndpointAliasReceipt, InstalledEndpointAliasFailure> =
        try {
            if (!isReservedSocket(socket)) return Validation.rejected(InstalledEndpointAliasFailure.ALIAS_REJECTED)
            val alias = socket.parent
            if (!Files.isSymbolicLink(alias)) return Validation.rejected(InstalledEndpointAliasFailure.ALIAS_REJECTED)
            val target = Files.readSymbolicLink(alias)
            if (
                !target.isAbsolute ||
                    target.normalize() != target ||
                    aliasFor(target) != alias ||
                    target.fileName.toString() != "run" ||
                    target.parent.fileName.toString() != "state"
            )
                return Validation.rejected(InstalledEndpointAliasFailure.ALIAS_REJECTED)
            val physicalIdentity =
                physicalDirectoryIdentity(target)
                    ?: return Validation.rejected(InstalledEndpointAliasFailure.PHYSICAL_DIRECTORY_REJECTED)
            val document =
                readAliasDocument(target, alias, physicalIdentity)
                    ?: return Validation.rejected(InstalledEndpointAliasFailure.RECEIPT_REJECTED)
            InstalledEndpointAliasReceipt.read(document)
        } catch (_: Exception) {
            Validation.rejected(InstalledEndpointAliasFailure.RECEIPT_REJECTED)
        }

    /** Detach the exact alias or finish a retirement whose prior caller already detached it. */
    fun retire(socket: Path): Validation<Unit, InstalledEndpointAliasFailure> {
        val target = socket.parent
        val alias = transportPath(socket).parent
        val receipt = target.resolve(RECEIPT)
        return try {
            if (!Files.notExists(socket, NOFOLLOW_LINKS))
                return Validation.rejected(InstalledEndpointAliasFailure.ALIAS_REJECTED)
            if (alias == target) return admitAbsentAliasReceipt(receipt)
            val attached = !Files.notExists(alias, NOFOLLOW_LINKS)
            if (!attached && Files.notExists(receipt, NOFOLLOW_LINKS)) return Validation.validated(Unit)
            val physical =
                physicalDirectoryIdentity(target)
                    ?: return Validation.rejected(InstalledEndpointAliasFailure.PHYSICAL_DIRECTORY_REJECTED)
            val document =
                readAliasDocument(target, alias, physical)
                    ?: return Validation.rejected(InstalledEndpointAliasFailure.RECEIPT_REJECTED)
            if (attached) {
                val admitted = InstalledEndpointAliasReceipt.read(document)
                if (admitted !is Validation.Validated)
                    return Validation.rejected(InstalledEndpointAliasFailure.ALIAS_REJECTED)
                Files.delete(admitted.value.alias)
            }
            Files.delete(receipt)
            Validation.validated(Unit)
        } catch (_: IOException) {
            Validation.rejected(InstalledEndpointAliasFailure.FILESYSTEM_REJECTED)
        } catch (_: SecurityException) {
            Validation.rejected(InstalledEndpointAliasFailure.FILESYSTEM_REJECTED)
        } catch (_: IllegalArgumentException) {
            Validation.rejected(InstalledEndpointAliasFailure.RECEIPT_REJECTED)
        }
    }

    private fun admitAbsentAliasReceipt(receipt: Path): Validation<Unit, InstalledEndpointAliasFailure> =
        if (Files.notExists(receipt, NOFOLLOW_LINKS)) Validation.validated(Unit)
        else Validation.rejected(InstalledEndpointAliasFailure.RECEIPT_REJECTED)

    private fun readAliasDocument(
        target: Path,
        alias: Path,
        physical: EndpointFileIdentity,
    ): EndpointAliasDocument? {
        val receipt = target.resolve(RECEIPT)
        if (!Files.isRegularFile(receipt, NOFOLLOW_LINKS) || Files.size(receipt) > 4096) return null
        val mode = Files.getPosixFilePermissions(receipt, NOFOLLOW_LINKS)
        if (mode != privateFile || identity(receipt)?.owner != physical.owner) return null
        val bytes = Files.newInputStream(receipt, NOFOLLOW_LINKS).use { it.readNBytes(4097) }
        if (bytes.size > 4096) return null
        val document = Json.decodeFromString<EndpointAliasDocument>(bytes.toString(StandardCharsets.UTF_8))
        return document.takeIf {
            it.schemaVersion == 1 &&
                it.alias == alias.toString() &&
                it.target == target.toString() &&
                it.targetIdentity == physical &&
                it.aliasIdentity.owner == physical.owner
        }
    }

    internal fun identity(path: Path): EndpointFileIdentity? {
        val values = Files.readAttributes(path, "unix:dev,ino,uid", NOFOLLOW_LINKS)
        val device = (values["dev"] as? Number)?.toLong() ?: return null
        val inode = (values["ino"] as? Number)?.toLong() ?: return null
        val owner = (values["uid"] as? Number)?.toLong() ?: return null
        return EndpointFileIdentity(device, inode, owner)
    }

    internal fun physicalDirectoryIdentity(path: Path): EndpointFileIdentity? =
        if (
            !path.isAbsolute ||
                path.normalize() != path ||
                path.toRealPath() != path ||
                !Files.isDirectory(path, NOFOLLOW_LINKS) ||
                Files.getPosixFilePermissions(path, NOFOLLOW_LINKS) != privateDirectory
        )
            null
        else identity(path)?.takeIf { it.owner == UnixSystem().uid }
}

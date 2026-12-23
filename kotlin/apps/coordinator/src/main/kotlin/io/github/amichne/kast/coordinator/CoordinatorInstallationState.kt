package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.protocol.ThreadBindingOwner
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.managed.ControlInventoryAccepted
import io.github.amichne.kast.distribution.managed.ControlInventoryAdmission
import io.github.amichne.kast.distribution.managed.ControlInventoryBoundary
import io.github.amichne.kast.distribution.managed.ControlInventoryFailure
import io.github.amichne.kast.distribution.managed.ControlInventoryResource
import io.github.amichne.kast.distribution.managed.ControlPayloadInventory
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.attribute.PosixFilePermissions
import java.security.MessageDigest
import java.util.HexFormat
import java.util.UUID
import kotlinx.serialization.json.*

internal enum class InstallationStateFailure {
    PATH_REJECTED,
    PAYLOAD_REJECTED,
    PAYLOAD_LIMIT_EXCEEDED,
    EPOCH_ABSENT,
    EPOCH_REJECTED,
    WRITE_REJECTED,
}

/** Creates one durable epoch only at coordinator startup. Inspection and frontend attachment do not reset it. */
internal object CoordinatorInstallationState {
    fun admit(root: Path): Refinement<ThreadBindingOwner.Installation, InstallationStateFailure> {
        val identity =
            when (val payload = identity(root, ControlInventoryAccepted::report)) {
                is Refinement.Refined -> payload.value
                is Refinement.Rejected -> return payload
            }
        return try {
            val installation = InstallationLayout.of(root).state
            val state = installation.directory
            Files.createDirectories(state)
            if (state.toRealPath() != state || !Files.isDirectory(state, LinkOption.NOFOLLOW_LINKS)) {
                return Refinement.Rejected(InstallationStateFailure.PATH_REJECTED)
            }
            Files.setPosixFilePermissions(state, PosixFilePermissions.fromString("rwx------"))
            val epoch = installation.epoch
            if (!Files.exists(epoch, LinkOption.NOFOLLOW_LINKS)) {
                val temporary = Files.createTempFile(state, ".epoch-", ".json")
                try {
                    Files.writeString(
                        temporary,
                        buildJsonObject {
                            put("schemaVersion", 1)
                            put("installation", identity)
                            put("epoch", UUID.randomUUID().toString())
                        }
                            .toString(),
                    )
                    Files.setPosixFilePermissions(temporary, PosixFilePermissions.fromString("rw-------"))
                    java.nio.channels.FileChannel.open(temporary, java.nio.file.StandardOpenOption.WRITE).use {
                        it.force(true)
                    }
                    try {
                        Files.createLink(epoch, temporary)
                    } catch (_: java.nio.file.FileAlreadyExistsException) {
                        /* Read and validate the winning owner. */
                    }
                    java.nio.channels.FileChannel.open(state, java.nio.file.StandardOpenOption.READ).use {
                        it.force(true)
                    }
                } finally {
                    Files.deleteIfExists(temporary)
                }
            }
            readEpoch(installation, identity)
        } catch (_: Exception) {
            Refinement.Rejected(InstallationStateFailure.WRITE_REJECTED)
        }
    }

    /** The private semantic service publishes its generation. Only legacy thread bindings persist an epoch. */
    fun admitSemantic(
        root: Path,
        generation: CoordinatorServiceGeneration,
    ): Refinement<ThreadBindingOwner.Installation, InstallationStateFailure> =
        when (val payload = identity(root, ControlInventoryAccepted::report)) {
            is Refinement.Rejected -> payload
            is Refinement.Refined ->
                when (val owner = ThreadBindingOwner.admit(payload.value, generation.toString())) {
                    is Refinement.Refined -> owner
                    is Refinement.Rejected -> Refinement.Rejected(InstallationStateFailure.EPOCH_REJECTED)
                }
        }

    /**
     * Passive proof against the physical immutable payload; it never creates state or epochs. Successful counters reach
     * only an explicit diagnostic sink. Rejected inventory diagnostics remain on stderr.
     */
    fun observe(
        root: Path,
        observeInventory: (ControlInventoryAccepted) -> Unit = {},
    ): Refinement<ThreadBindingOwner.Installation, InstallationStateFailure> =
        when (val payload = identity(root, observeInventory)) {
            is Refinement.Rejected -> payload
            is Refinement.Refined -> readEpoch(InstallationLayout.of(root).state, payload.value)
        }

    private fun readEpoch(
        installation: InstallationLayout.State,
        identity: String,
    ): Refinement<ThreadBindingOwner.Installation, InstallationStateFailure> {
        val state = installation.directory
        return try {
            if (
                !Files.readAttributes(
                        state,
                        java.nio.file.attribute.BasicFileAttributes::class.java,
                        LinkOption.NOFOLLOW_LINKS,
                    )
                    .isDirectory || state.toRealPath() != state
            )
                return Refinement.Rejected(InstallationStateFailure.EPOCH_REJECTED)
            val epoch = installation.epoch
            val attributes =
                Files.readAttributes(
                    epoch,
                    java.nio.file.attribute.BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
            if (!attributes.isRegularFile || attributes.size() > CoordinatorOperationalLimits.maximumEpochBytes) {
                return Refinement.Rejected(InstallationStateFailure.EPOCH_REJECTED)
            }
            val document =
                Files.newInputStream(epoch, LinkOption.NOFOLLOW_LINKS).use {
                    val bytes = it.readNBytes(CoordinatorOperationalLimits.maximumEpochBytes + 1)
                    if (bytes.size > CoordinatorOperationalLimits.maximumEpochBytes)
                        return Refinement.Rejected(InstallationStateFailure.EPOCH_REJECTED)
                    Json.parseToJsonElement(bytes.toString(Charsets.UTF_8)).jsonObject
                }
            if (
                document.keys != setOf("schemaVersion", "installation", "epoch") ||
                    document["schemaVersion"] != JsonPrimitive(1) ||
                    document["installation"] != JsonPrimitive(identity)
            ) {
                return Refinement.Rejected(InstallationStateFailure.EPOCH_REJECTED)
            }
            val raw =
                (document["epoch"] as? JsonPrimitive)?.contentOrNull
                    ?: return Refinement.Rejected(InstallationStateFailure.EPOCH_REJECTED)
            when (val owner = ThreadBindingOwner.admit(identity, raw)) {
                is Refinement.Refined -> owner
                is Refinement.Rejected -> Refinement.Rejected(InstallationStateFailure.EPOCH_REJECTED)
            }
        } catch (_: java.nio.file.NoSuchFileException) {
            Refinement.Rejected(InstallationStateFailure.EPOCH_ABSENT)
        } catch (_: Exception) {
            Refinement.Rejected(InstallationStateFailure.EPOCH_REJECTED)
        }
    }

    /** Immutable control payload plus physical installation root; mutable configuration/state are excluded. */
    private fun identity(
        root: Path,
        observeInventory: (ControlInventoryAccepted) -> Unit,
    ): Refinement<String, InstallationStateFailure> {
        return try {
            if (root.toRealPath() != root) return Refinement.Rejected(InstallationStateFailure.PATH_REJECTED)
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(root.toString().toByteArray(Charsets.UTF_8))
            var totalBytes = 0L
            val inventory =
                when (val admitted = ControlPayloadInventory.admit(root)) {
                    is ControlInventoryAdmission.Admitted -> admitted
                    is ControlInventoryAdmission.Rejected -> {
                        admitted.report(ControlInventoryBoundary.RUNTIME_IDENTITY)
                        return Refinement.Rejected(
                            if (admitted.failure == ControlInventoryFailure.LIMIT_EXCEEDED)
                                InstallationStateFailure.PAYLOAD_LIMIT_EXCEEDED
                            else InstallationStateFailure.PAYLOAD_REJECTED
                        )
                    }
                }
            for (file in inventory.files) {
                digest.update(0)
                digest.update(root.relativize(file).toString().toByteArray(Charsets.UTF_8))
                digest.update(0)
                Files.newInputStream(file, LinkOption.NOFOLLOW_LINKS).use { input ->
                    val buffer = ByteArray(64 * 1_024)
                    while (true) {
                        val size = input.read(buffer)
                        if (size < 0) break
                        totalBytes += size
                        if (totalBytes > CoordinatorOperationalLimits.maximumInventoryBytes) {
                            ControlPayloadInventory.exceeded(
                                    ControlInventoryResource.PAYLOAD_BYTES,
                                    CoordinatorOperationalLimits.maximumInventoryBytes.toLong(),
                                    totalBytes,
                                )
                                .report(ControlInventoryBoundary.RUNTIME_IDENTITY)
                            return Refinement.Rejected(InstallationStateFailure.PAYLOAD_LIMIT_EXCEEDED)
                        }
                        digest.update(buffer, 0, size)
                    }
                }
            }
            observeInventory(inventory.observation(ControlInventoryBoundary.RUNTIME_IDENTITY))
            Refinement.Refined("sha256:" + HexFormat.of().formatHex(digest.digest()))
        } catch (_: Exception) {
            Refinement.Rejected(InstallationStateFailure.PAYLOAD_REJECTED)
        }
    }
}

internal fun InstallationStateFailure.serverFailure(): CoordinatorServerFailure =
    when (this) {
        InstallationStateFailure.PAYLOAD_LIMIT_EXCEEDED -> CoordinatorServerFailure.PAYLOAD_LIMIT_EXCEEDED
        InstallationStateFailure.PATH_REJECTED,
        InstallationStateFailure.PAYLOAD_REJECTED,
        InstallationStateFailure.EPOCH_ABSENT,
        InstallationStateFailure.EPOCH_REJECTED,
        InstallationStateFailure.WRITE_REJECTED -> CoordinatorServerFailure.STATE_DIRECTORY_REJECTED
    }

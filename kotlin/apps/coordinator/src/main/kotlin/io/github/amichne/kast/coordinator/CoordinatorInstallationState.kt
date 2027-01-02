package io.github.amichne.kast.coordinator

import io.github.amichne.kast.coordinator.protocol.ThreadBindingOwner
import io.github.amichne.kast.distribution.managed.ControlInventoryAdmission
import io.github.amichne.kast.distribution.managed.ControlInventoryBoundary
import io.github.amichne.kast.distribution.managed.ControlInventoryFailure
import io.github.amichne.kast.distribution.managed.ControlInventoryResource
import io.github.amichne.kast.distribution.managed.ControlPayloadInventory
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.security.MessageDigest
import java.util.HexFormat

internal enum class InstallationStateFailure {
    PATH_REJECTED,
    PAYLOAD_REJECTED,
    PAYLOAD_LIMIT_EXCEEDED,
    EPOCH_REJECTED,
}

/** Binds one coordinator start to the payload identity of its installation. */
internal object CoordinatorInstallationState {

    /** The private semantic service publishes [generation]; no installation state is read or written. */
    fun admitSemantic(
        root: Path,
        generation: CoordinatorServiceGeneration,
    ): Refinement<ThreadBindingOwner.Installation, InstallationStateFailure> =
        when (val payload = identity(root)) {
            is Refinement.Rejected -> payload
            is Refinement.Refined ->
                when (val owner = ThreadBindingOwner.admit(payload.value, generation.toString())) {
                    is Refinement.Refined -> owner
                    is Refinement.Rejected -> Refinement.Rejected(InstallationStateFailure.EPOCH_REJECTED)
                }
        }

    /** Immutable control payload plus physical installation root; mutable configuration/state are excluded. */
    private fun identity(root: Path): Refinement<String, InstallationStateFailure> {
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
            inventory.observation(ControlInventoryBoundary.RUNTIME_IDENTITY).report()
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
        InstallationStateFailure.EPOCH_REJECTED -> CoordinatorServerFailure.STATE_DIRECTORY_REJECTED
    }

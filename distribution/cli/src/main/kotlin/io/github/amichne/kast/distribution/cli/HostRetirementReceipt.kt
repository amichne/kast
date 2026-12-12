package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable

/** Older Control builds strictly decode the generation receipt. Keep this optional evidence in a separate file. */
@Serializable
internal data class HostRetirementReceipt(
    val generation: ContainerGenerationRetirement,
    val retiredHost: RetiredHostIdentity,
    val retirementFile: RetirementFileIdentity,
    @Required val schemaVersion: Int = 1,
)

@Serializable internal data class RetiredHostIdentity(val pid: Long, val lifetime: String)

@Serializable
internal data class RetirementFileIdentity(val keySha256: String, val createdAt: String, val modifiedAt: String)

internal val AdmittedContainer.hostRetirement: Path
    get() = directory.resolve("generation-retirement-host.json")

/** The caller already published the standard receipt. Missing optional evidence never promotes a later lock. */
internal fun recordRetiredHost(container: AdmittedContainer, beforeShutdown: RetiringHost) {
    val recorded = containerFiles {
        invalidateRetiredHost(container)
        if (beforeShutdown !is RetiringHost.Observed) return@containerFiles Refinement.Refined(Unit)
        if (beforeShutdown.container !== container || !ideStopped(container))
            return@containerFiles Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
        val receipt =
            when (val admitted = hostReceipt(container, beforeShutdown.identity)) {
                is Refinement.Refined -> admitted.value
                is Refinement.Rejected -> return@containerFiles admitted
            }
        if (!Files.notExists(container.hostRetirement, NOFOLLOW_LINKS))
            return@containerFiles Refinement.Rejected(ContainerFailure.FOREIGN_STATE)
        val temporary = container.directory.resolve(".retirement-host-${UUID.randomUUID()}")
        try {
            writeContainerRecord(temporary, receipt)
            Files.move(temporary, container.hostRetirement, ATOMIC_MOVE)
        } finally {
            Files.deleteIfExists(temporary)
        }
        Refinement.Refined(Unit)
    }
    if (recorded is Refinement.Rejected)
        containerProgress(ContainerStage.PROFILE_LOCK_RECORD, ContainerStageOutcome.REJECTED)
}

/** Removing the primary receipt invalidates any orphan proof even in builds that do not know this file. */
internal fun invalidateRetiredHost(container: AdmittedContainer) {
    val path = container.hostRetirement
    if (privateRetirementRecord(path)) Files.delete(path)
}

internal fun readRetiredHost(container: AdmittedContainer): Refinement<HostRetirementReceipt, ContainerFailure> =
    containerFiles {
        val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
        val path = container.hostRetirement
        if (!privateRetirementRecord(path)) return@containerFiles rejected
        val read = readContainerRecord<HostRetirementReceipt>(path)
        if (read !is Refinement.Refined) return@containerFiles rejected
        val expected = hostReceipt(container, read.value.retiredHost)
        if (expected == read) read else rejected
    }

/** A legacy stop can replace the standard receipt with byte-identical JSON after a launch. Bind the file as well. */
private fun hostReceipt(
    container: AdmittedContainer,
    owner: RetiredHostIdentity,
): Refinement<HostRetirementReceipt, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    if (owner.pid !in 1..Int.MAX_VALUE.toLong() || !hostLifetime.matches(owner.lifetime)) return rejected
    val path = container.directory.resolve("generation-retirement.json")
    if (!privateRetirementRecord(path) || admitContainerRetirement(container) !is Refinement.Refined) return rejected
    val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
    val key = attributes.fileKey() ?: return rejected
    val identity =
        RetirementFileIdentity(
            sha256Text(key.toString()),
            attributes.creationTime().toString(),
            attributes.lastModifiedTime().toString(),
        )
    return Refinement.Refined(HostRetirementReceipt(retirementBinding(container), owner, identity))
}

private val hostLifetime = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

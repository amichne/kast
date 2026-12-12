package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.attribute.BasicFileAttributes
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

/** A legacy rewrite can strand unowned evidence. A fresh retirement never needs to overwrite it. */
internal fun AdmittedContainer.hostRetirement(file: RetirementFileIdentity): Path {
    val digest = sha256Text("${file.keySha256}\n${file.createdAt}\n${file.modifiedAt}")
    return directory.resolve("generation-retirement-host-$digest.json")
}

internal fun readRetiredHost(container: AdmittedContainer): Refinement<HostRetirementReceipt, ContainerFailure> =
    containerFiles {
        when (val current = retirementIdentity(container)) {
            is Refinement.Rejected -> current
            is Refinement.Refined -> readCurrentRetirement(container, current.value)
        }
    }

private fun readCurrentRetirement(
    container: AdmittedContainer,
    file: RetirementFileIdentity,
): Refinement<HostRetirementReceipt, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    val path = container.hostRetirement(file)
    if (!privateRetirementRecord(path)) return rejected
    val read = readContainerRecord<HostRetirementReceipt>(path)
    if (read !is Refinement.Refined || read.value.retirementFile != file) return rejected
    val expected = hostReceipt(container, read.value.retiredHost)
    return if (expected == read) read else rejected
}

internal fun hostReceipt(
    container: AdmittedContainer,
    owner: RetiredHostIdentity,
): Refinement<HostRetirementReceipt, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
    if (owner.pid !in 1..Int.MAX_VALUE.toLong() || !hostLifetime.matches(owner.lifetime)) return rejected
    return when (val current = retirementIdentity(container)) {
        is Refinement.Rejected -> current
        is Refinement.Refined ->
            Refinement.Refined(HostRetirementReceipt(retirementBinding(container), owner, current.value))
    }
}

/** A legacy stop can replace the standard receipt with byte-identical JSON after a launch. Bind the file as well. */
internal fun retirementIdentity(container: AdmittedContainer): Refinement<RetirementFileIdentity, ContainerFailure> {
    val rejected = Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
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
    return Refinement.Refined(identity)
}

private val hostLifetime = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.ElapsedTimeAllowance
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/**
 * A runtime change can replace only a generation whose exact Host has already retired. A current generation whose Host
 * has stopped refreshes the index snapshot before the Host starts again.
 */
internal fun prepareContainerGeneration(
    lease: ContainerQueryLease,
    runtime: AdmittedContainerRuntime,
    allowance: ElapsedTimeAllowance,
    waiting: ContainerPreparationWait,
    seedHostProbe: WorkspaceSeedHostProbe = WorkspaceSeedHostProbe { _, _, _ -> WorkspaceSeedEndpoint.UNPROVEN },
    seedClone: (Path, Path, WorkspaceSeedScope) -> WorkspaceSeedClone = ::cloneWorkspaceSystem,
): Refinement<AdmittedContainer, ContainerFailure> =
    withContainerPreparationLock(lease, allowance, waiting) {
        val store = ContainerStore(lease.workspace.store, runtime.manifest.platform, seedHostProbe, seedClone)
        when (val current = lease.admitGeneration()) {
            is Refinement.Rejected -> current
            is Refinement.Refined ->
                if (current.value.runtime.archiveSha256 == runtime.archiveSha256)
                    current.also { store.captureStoppedHostSnapshot(current.value) }
                else store.rebuildRetiredGeneration(current.value, runtime)
        }
    }

internal fun admitContainerRetirement(
    container: AdmittedContainer,
): Refinement<ContainerGenerationRetirement, ContainerFailure> {
    val path = container.directory.resolve("generation-retirement.json")
    if (Files.notExists(path, NOFOLLOW_LINKS)) return Refinement.Rejected(ContainerFailure.RUNTIME_MISMATCH)
    return when (val record = readContainerRetirement(path)) {
        is Refinement.Rejected -> record
        is Refinement.Refined ->
            if (record.value == retirementBinding(container, record.value.retiredHost)) record
            else Refinement.Rejected(ContainerFailure.RUNTIME_MISMATCH)
    }
}

internal fun readContainerRetirement(path: Path): Refinement<ContainerGenerationRetirement, ContainerFailure> =
    when (val record = readContainerRecord<ContainerGenerationRetirement>(path)) {
        is Refinement.Rejected -> record
        is Refinement.Refined ->
            if (
                validRetiredHost(record.value) &&
                    runtimeDigest.matches(record.value.workspaceRecordSha256) &&
                    runtimeDigest.matches(record.value.generationRecordSha256)
            )
                record
            else Refinement.Rejected(ContainerFailure.INVALID_RECORD)
    }

private fun validRetiredHost(record: ContainerGenerationRetirement): Boolean {
    val host = record.retiredHost ?: return record.schemaVersion == 1
    return record.schemaVersion == 2 &&
        host.pid in 1..Int.MAX_VALUE.toLong() &&
        java.util.UUID.fromString(host.lifetime).toString() == host.lifetime
}

internal fun retirementBinding(container: AdmittedContainer, host: RetiredHostIdentity? = null) =
    ContainerGenerationRetirement(
        sha256(container.directory.resolve("container.json")),
        sha256(container.directory.resolve("generation.json")),
        schemaVersion = if (host == null) 1 else 2,
        retiredHost = host,
    )

package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostExitIndexState
import io.github.amichne.kast.distribution.contract.HostExitReason
import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.Path

internal fun platform(): ContainerPlatform = (ContainerPlatform.current() as Refinement.Refined).value

internal fun exitRecord(): HostExitRecord =
    HostExitRecord(HostExitReason.IDLE, HostExitIndexState.SMART, "123e4567-e89b-12d3-a456-426614174000")

internal fun replaceExit(container: AdmittedContainer, record: HostExitRecord) {
    for (storage in listOf("caches", "index")) Files.createDirectories(container.state.resolve("system/$storage"))
    Files.deleteIfExists(HostExitRecord.path(container.state))
    writeContainerRecord(HostExitRecord.path(container.state), record)
}

/** The seed result that a workspace recorded. */
internal fun seedResult(container: AdmittedContainer): WorkspaceSeedResult =
    (readContainerRecord<WorkspaceSeedRecord>(container.state.resolve("workspace-seed.json")) as Refinement.Refined)
        .value
        .result

internal fun creation(
    store: ContainerStore,
    temporary: Path,
    name: String,
    gradle: Path?,
    sharing: WorkspaceDependencySharing,
): AdmittedContainerCreation {
    val workspace = Files.createDirectory(temporary.resolve(name)).toRealPath()
    return (store.admitCreation(ContainerCommand.Create(name, null, gradle?.toString(), false), workspace, sharing)
            as Refinement.Refined)
        .value
}

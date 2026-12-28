package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.UUID

internal fun containerStore(root: Path): Refinement<ContainerStore, ContainerFailure> =
    when (val platform = ContainerPlatform.current()) {
        is Refinement.Rejected -> platform
        is Refinement.Refined -> Refinement.Refined(ContainerStore(root, platform.value))
    }

internal fun containerDisposition(container: AdmittedContainer): Refinement<ContainerState, ContainerFailure> =
    containerFiles {
        if (Files.notExists(container.stopped, NOFOLLOW_LINKS)) Refinement.Refined(ContainerState.ENABLED)
        else
            when (val record = readContainerRecord<ContainerStopRecord>(container.stopped)) {
                is Refinement.Rejected -> record
                is Refinement.Refined ->
                    if (record.value == ContainerStopRecord(container.id.text))
                        Refinement.Refined(ContainerState.STOPPED)
                    else Refinement.Rejected(ContainerFailure.INVALID_RECORD)
            }
    }

/** The caller already published the standard receipt. Missing optional evidence never promotes a later lock. */
internal fun recordRetiredHost(container: AdmittedContainer, beforeShutdown: RetiringHost) {
    val recorded = containerFiles {
        if (beforeShutdown !is RetiringHost.Observed) return@containerFiles Refinement.Refined(Unit)
        if (beforeShutdown.container !== container || !ideStopped(container))
            return@containerFiles Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
        when (val admitted = hostReceipt(container, beforeShutdown.identity)) {
            is Refinement.Refined -> publishRetiredHost(container, admitted.value)
            is Refinement.Rejected -> admitted
        }
    }
    if (recorded is Refinement.Rejected)
        containerProgress(ContainerStage.PROFILE_LOCK_RECORD, ContainerStageOutcome.REJECTED)
}

private fun publishRetiredHost(
    container: AdmittedContainer,
    receipt: HostRetirementReceipt,
): Refinement<Unit, ContainerFailure> {
    val temporary = container.directory.resolve(".retirement-host-${UUID.randomUUID()}")
    writeContainerRecord(temporary, receipt)
    val key = retirementFileKey(temporary) ?: return Refinement.Rejected(ContainerFailure.FOREIGN_STATE)
    return try {
        // Linking a completed private record fails if the name is occupied. Recovery requires a single link.
        Files.createLink(container.hostRetirement(receipt.retirementFile), temporary)
        Refinement.Refined(Unit)
    } catch (_: FileAlreadyExistsException) {
        Refinement.Rejected(ContainerFailure.FOREIGN_STATE)
    } catch (_: UnsupportedOperationException) {
        Refinement.Rejected(ContainerFailure.FILESYSTEM_UNAVAILABLE)
    } finally {
        if (retirementFileKey(temporary) == key) Files.delete(temporary)
    }
}

/** Called under the workspace lease while the original generation and its primary receipt can prove ownership. */
internal fun invalidateRetiredHost(container: AdmittedContainer) {
    val current = retirementIdentity(container)
    if (current !is Refinement.Refined) return
    val path = container.hostRetirement(current.value)
    if (!privateRetirementRecord(path)) return
    val key = retirementFileKey(path) ?: return
    val proof = readRetiredHost(container)
    if (proof !is Refinement.Refined || proof.value.retirementFile != current.value) return
    if (privateRetirementRecord(path) && retirementFileKey(path) == key) Files.delete(path)
}

/** Explicit semantic use consumes retirement proof before a Host can start again. */
internal fun resumeContainerState(container: AdmittedContainer): Refinement<Unit, ContainerFailure> = containerFiles {
    val retirement = container.directory.resolve("generation-retirement.json")
    if (!Files.notExists(retirement, NOFOLLOW_LINKS)) {
        when (val record = readContainerRetirement(retirement)) {
            is Refinement.Rejected -> return@containerFiles record
            is Refinement.Refined -> {
                invalidateRetiredHost(container)
                Files.delete(retirement)
            }
        }
    }
    when (val state = containerDisposition(container)) {
        is Refinement.Rejected -> state
        is Refinement.Refined -> {
            if (state.value == ContainerState.STOPPED) Files.delete(container.stopped)
            Refinement.Refined(Unit)
        }
    }
}

internal fun shutdownContainerHost(
    container: AdmittedContainer,
    environment: Map<String, String>,
    session: OwnedChildSession,
    diagnostics: OwnedChildOutput.Diagnostics = OwnedChildOutput.Diagnostics(),
): Refinement<Unit, ContainerFailure> {
    val installation =
        when (val root = resolveManagementRoot(environment)) {
            is ManagementRootResolution.Rejected -> return Refinement.Rejected(ContainerFailure.RUNTIME_UNAVAILABLE)
            is ManagementRootResolution.Selected -> selectedInstallation(root.root).version.path
        }
    val manifest = readBundledManifest(installation)
    if (
        manifest !is BundledManifestRead.Read ||
            !payloadOwned(installation, manifest.manifest, InstallationLayout.Relative.SERVICE_EXECUTABLE.value)
    )
        return Refinement.Rejected(ContainerFailure.RUNTIME_UNAVAILABLE)
    containerProgress(ContainerStage.SHUTDOWN, ContainerStageOutcome.STARTED)
    val exit =
        session.run(
            listOf(InstallationLayout.of(installation).payload.serviceExecutable.toString(), "disable"),
            container.home,
            containerEnvironment(container, environment),
            diagnostics,
        )
    containerProgress(
        ContainerStage.SHUTDOWN,
        if (exit == 0) ContainerStageOutcome.COMPLETED else ContainerStageOutcome.REJECTED,
    )
    return when (exit) {
        0 -> Refinement.Refined(Unit)
        PublicQuerySignal.INTERRUPT.exit -> Refinement.Rejected(ContainerFailure.CANCELLED_INTERRUPT)
        PublicQuerySignal.TERMINATE.exit -> Refinement.Rejected(ContainerFailure.CANCELLED_TERMINATE)
        else -> Refinement.Rejected(shutdownFailure(exit, diagnostics.lastLine))
    }
}

/**
 * Only a rejected initial inspection can be reconsidered with the workspace's own retirement evidence. An unfinished
 * edit has its own next step, so it also keeps its name.
 */
internal fun shutdownFailure(exit: Int, report: String?): ContainerFailure {
    val rejection = admitServiceRejection(report)
    if (exit != SERVICE_REJECTED_EXIT || rejection !is ServiceRejection.Host) return ContainerFailure.SHUTDOWN_FAILED
    return EXPLAINED_HOST_FAILURES.firstOrNull { it.name == rejection.failure.code } ?: ContainerFailure.SHUTDOWN_FAILED
}

private val EXPLAINED_HOST_FAILURES = listOf(ContainerFailure.PROFILE_LOCK_UNPROVEN, ContainerFailure.EDIT_UNFINISHED)

// KastServiceMain's exit for an admitted service rejection. A lost child is never a clean stop.
private const val SERVICE_REJECTED_EXIT = 64

package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.ManagementRoot
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

/** A rejection names the Host or coordinator that did not stop, and the failure that process reported. */
internal fun retireManagedProduct(
    root: Path,
    home: Path,
    environment: Map<String, String>,
): Refinement<Unit, ManagedRetirementRejection> {
    val store =
        when (val selected = containerStore(ManagementRoot.of(root).share.workspaceStore)) {
            is Refinement.Rejected ->
                return Refinement.Rejected(ManagedRetirementRejection.Workspaces(selected.failure))
            is Refinement.Refined -> selected.value
        }
    val lifecycle =
        when (
            val admitted =
                InstallationLifecycle.admitProduct(root, home, environment, store.platform, LifecycleExecution())
        ) {
            is Refinement.Rejected ->
                return Refinement.Rejected(ManagedRetirementRejection.Workspaces(admitted.failure))
            is Refinement.Refined -> admitted.value
        }
    val session = OwnedChildSession()
    val selectedEnvironment = environment + mapOf("KAST_INSTALL_ROOT" to root.toString(), "HOME" to home.toString())
    return retireAdmittedProduct(store, lifecycle::fenceManagedProduct, lifecycle::retireCoordinator) {
        container,
        diagnostics ->
        shutdownContainerHost(container, selectedEnvironment, session, diagnostics)
    }
}

/** Retirement stops at the first Host that does not stop, and names it with the failure document it wrote last. */
internal fun retireAdmittedProduct(
    store: ContainerStore,
    fence: () -> Refinement<Unit, ContainerFailure>,
    retireCoordinator: () -> LifecycleEffect,
    keepsHost: (AdmittedContainer) -> Boolean = ::unfinishedEditKeepsHost,
    retireHost: (AdmittedContainer, OwnedChildOutput.Diagnostics) -> Refinement<Unit, ContainerFailure>,
): Refinement<Unit, ManagedRetirementRejection> {
    var rejectedHost: ManagedRetirementRejection.Host? = null
    val outcome =
        retireManagedWorkspaces(
            store,
            { containers ->
                // The fence refuses every request, and so the restore that ends the edit. This check comes first.
                val kept = containers.firstOrNull(keepsHost)
                if (kept == null) fence()
                else {
                    rejectedHost =
                        ManagedRetirementRejection.Host(
                            workspace = kept.workspace.toString(),
                            failure = ContainerFailure.EDIT_UNFINISHED,
                            reported = null,
                        )
                    Refinement.Rejected(ContainerFailure.EDIT_UNFINISHED)
                }
            },
        ) { container ->
            val diagnostics = OwnedChildOutput.Diagnostics()
            settleWorkspaceHost(container, retireHost(container, diagnostics)).also { retired ->
                if (retired is Refinement.Rejected) {
                    val reported = admitServiceRejection(diagnostics.lastLine) as? ServiceRejection.Host
                    rejectedHost =
                        ManagedRetirementRejection.Host(
                            container.workspace.toString(),
                            retired.failure,
                            reported?.failure,
                        )
                }
            }
        }
    if (outcome is Refinement.Rejected)
        return Refinement.Rejected(rejectedHost ?: ManagedRetirementRejection.Workspaces(outcome.failure))
    return when (val retired = retireCoordinator()) {
        is LifecycleEffect.Rejected ->
            Refinement.Rejected(ManagedRetirementRejection.Coordinator(retired.failure, retired.reported))
        LifecycleEffect.Completed -> {
            reclaimVanishedWorkspaces(store)
            Refinement.Refined(Unit)
        }
    }
}

/** No fence or Host effect is allowed until every known workspace has an exclusive lease. */
internal fun retireManagedWorkspaces(
    store: ContainerStore,
    fence: (List<AdmittedContainer>) -> Refinement<Unit, ContainerFailure>,
    retire: (AdmittedContainer) -> Refinement<Unit, ContainerFailure>,
): Refinement<Unit, ContainerFailure> = retireSelectedWorkspaces(store, store::enumerate, fence, retire)

internal fun retireSelectedWorkspaces(
    store: ContainerStore,
    select: () -> Refinement<List<ContainerStoreEntry>, ContainerFailure>,
    fence: (List<AdmittedContainer>) -> Refinement<Unit, ContainerFailure>,
    retire: (AdmittedContainer) -> Refinement<Unit, ContainerFailure>,
): Refinement<Unit, ContainerFailure> {
    val entries =
        when (val selected = select()) {
            is Refinement.Rejected -> return selected
            is Refinement.Refined -> selected.value
        }
    when (val admitted = requireAdmittedWorkspaceEntries(entries)) {
        is Refinement.Rejected -> return admitted
        is Refinement.Refined -> Unit
    }
    return withContainerLock(store.root) {
        val current =
            when (val selected = select()) {
                is Refinement.Rejected -> return@withContainerLock selected
                is Refinement.Refined -> selected.value
            }
        val containers =
            when (val admitted = admitWorkspaceGenerations(store, current)) {
                is Refinement.Rejected -> return@withContainerLock admitted
                is Refinement.Refined -> admitted.value
            }
        ContainerQueryLease.whileAllIdle(containers) {
            when (val fenced = fence(containers)) {
                is Refinement.Rejected -> fenced
                is Refinement.Refined -> retireGenerations(store, containers, retire)
            }
        }
    }
}

/** Every scoped entry must be admitted; one rejected record rejects the whole scope. */
internal fun requireAdmittedWorkspaceEntries(
    entries: List<ContainerStoreEntry>
): Refinement<List<ContainerStoreEntry>, ContainerFailure> {
    for (entry in entries) if (entry is ContainerStoreEntry.Rejected)
        return rejectWorkspaceEntry(entry.directory, entry.failure)
    return Refinement.Refined(entries)
}

internal fun retireGenerations(
    store: ContainerStore,
    containers: List<AdmittedContainer>,
    retire: (AdmittedContainer) -> Refinement<Unit, ContainerFailure>,
): Refinement<Unit, ContainerFailure> {
    for (container in containers) {
        val beforeShutdown = RetiringHost.inspect(container)
        when (val retired = retire(container)) {
            is Refinement.Rejected -> return retired
            is Refinement.Refined -> Unit
        }
        when (val recorded = store.recordRetirement(container, beforeShutdown)) {
            is Refinement.Rejected -> return recorded
            is Refinement.Refined -> Unit
        }
    }
    return Refinement.Refined(Unit)
}

internal fun admitWorkspaceGenerations(
    store: ContainerStore,
    entries: List<ContainerStoreEntry>,
): Refinement<List<AdmittedContainer>, ContainerFailure> {
    val containers = mutableListOf<AdmittedContainer>()
    for (entry in entries) {
        when (val admitted = admitWorkspaceGeneration(store, entry)) {
            is Refinement.Rejected -> return admitted
            is Refinement.Refined -> containers += admitted.value
        }
    }
    return Refinement.Refined(containers.sortedBy { it.id.text })
}

internal fun admitWorkspaceGeneration(
    store: ContainerStore,
    entry: ContainerStoreEntry,
): Refinement<AdmittedContainer, ContainerFailure> =
    when (entry) {
        is ContainerStoreEntry.Rejected -> rejectWorkspaceEntry(entry.directory, entry.failure)
        is ContainerStoreEntry.Admitted ->
            when (val generation = store.admitGeneration(entry.workspace)) {
                is Refinement.Rejected -> rejectWorkspaceEntry(entry.workspace.directory, generation.failure)
                is Refinement.Refined -> generation
            }
    }

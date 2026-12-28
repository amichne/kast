package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.HostedServiceStatus
import io.github.amichne.kast.distribution.contract.InstalledBuildIdentity
import io.github.amichne.kast.distribution.contract.UpdatePolicy

/** Every line states a fact, states that the thing is not running, or says why neither could be told. */
internal fun InstallationStatus.asText(): String = buildList {
    add("Command: $commandPath")
    add("Installation: ${resolvedInstallationPath.text { it }}")
    add("Control installed: ${installedVersion.text { it }}")
    add("Coordinator: ${coordinatorText(loadedVersion)}")
    add("Installed build: ${installedBuild.text(::buildText)}")
    addAll(productStatusLines(product))
    add("Update policy: ${updatePolicy.text(::policyText)}")
    add("Unresolved transaction: ${unresolvedTransaction.text { transactionText(it, updatePolicy.value) }}")
    addAll(hostedServices.value.orEmpty().flatMap(::hostStatusLines))
    if (hostedServices.reason == HOST_EVIDENCE_REJECTED) add("Host loaded: ${couldNotTell(hostedServices.reason)}")
    // The coordinator does not observe these two; its own line already says whether it could be asked.
    activeWorkspaces.value?.let {
        add("Active workspaces: ${it.joinToString().ifEmpty { "none" }}")
        add("Live connections: ${liveConnections.text(Int::toString)}")
    }
    add("One-shot requests in flight: ${oneShotRequestsInFlight.text(Int::toString)}")
    addAll(workspacesText(workspaces))
}
    .joinToString("\n")

private fun <T> Observation<T>.text(render: (T) -> String): String = value?.let(render) ?: couldNotTell(reason)

internal fun couldNotTell(reason: String?): String = "could not tell (${words(reason.orEmpty())})"

private fun words(code: String): String = code.lowercase().replace('_', ' ')

private fun coordinatorText(loadedVersion: Observation<String>): String =
    loadedVersion.value?.let { "running, version $it" }
        ?: when (loadedVersion.reason) {
            RuntimeObservationFailure.COORDINATOR_NOT_RUNNING.name -> "not running"
            RuntimeObservationFailure.COORDINATOR_SOCKET_REMAINS.name ->
                "recorded process exited. A query checks the remaining socket before startup."
            RuntimeObservationFailure.COORDINATOR_SOCKET_MISMATCH.name ->
                "startup blocked. The socket differs from the exited coordinator’s socket. Run `kast reset` to preview recovery."
            RuntimeObservationFailure.COORDINATOR_SOCKET_UNRECORDED.name ->
                "startup blocked. No coordinator record identifies the socket. Run `kast reset` to preview recovery."
            RuntimeObservationFailure.COORDINATOR_SOCKET_UNVERIFIED.name ->
                "startup blocked. Socket ownership could not be verified. Run `kast reset` to preview recovery."
            RuntimeObservationFailure.COORDINATOR_STARTING.name -> "starting"
            RuntimeObservationFailure.COORDINATOR_STARTUP_REJECTED.name -> "not running; its last startup failed"
            RuntimeObservationFailure.EXCHANGE_UNAVAILABLE.name -> "could not tell (no answer on its socket)"
            LOADED_VERSION_UNAVAILABLE -> "running, version unknown"
            else -> couldNotTell(loadedVersion.reason)
        }

private fun buildText(build: InstalledBuildIdentity): String {
    val main = build.mainRevision?.let { if (it == build.buildRevision) " on main" else "; main $it" }.orEmpty()
    return "${build.releaseTag}, commit ${build.buildRevision}$main"
}

private fun policyText(policy: UpdatePolicy): String =
    when (policy) {
        UpdatePolicy.TrackStable -> "follows the stable channel"
        UpdatePolicy.TrackMain -> "follows the preview channel"
        is UpdatePolicy.PinnedBuild -> "pinned to ${policy.identity.releaseTag}"
    }

private fun transactionText(pending: PendingInstallationRecords, policy: UpdatePolicy?): String =
    if (pending.records.isEmpty()) "none"
    else "${pending.records.joinToString { words(it.name) }}; run `${recoveryCommand(pending, policy)}` to finish it"

/**
 * The command that finishes an unresolved transaction. `kast upgrade` finishes a replacement journal whatever it
 * selects, and retires and switches again after a held shutdown. A pin rejects an unqualified upgrade, so a held
 * shutdown under a pin reinstalls the installed build. A local build requires the original artifact directory.
 */
internal fun recoveryCommand(pending: PendingInstallationRecords, policy: UpdatePolicy?): String =
    when {
        pending.records != listOf(PendingInstallationRecord.SHUTDOWN_FENCE) -> "kast upgrade"
        pending.localArtifactRequired -> "kast install --local-artifact DIR"
        policy is UpdatePolicy.PinnedBuild -> "kast upgrade --repair"
        else -> "kast upgrade"
    }

private fun productStatusLines(product: Observation<InstalledProductReference>): List<String> =
    product.value
        ?.let {
            listOf(
                "Product release: ${it.releaseTag}; embedded build: ${it.version}",
                "Runtime archive: ${it.runtimeArchiveSha256}",
            )
        }
        .orEmpty()

private fun workspacesText(workspaces: Observation<List<ManagedWorkspaceStatus>>): List<String> {
    val none = workspaces.reason == ContainerFailure.NOT_FOUND.name || workspaces.value?.isEmpty() == true
    return if (none) listOf("Workspace: none prepared in this scope")
    else workspaces.value?.flatMap(::workspaceStatusLines) ?: listOf("Workspace: ${couldNotTell(workspaces.reason)}")
}

private fun workspaceStatusLines(workspace: ManagedWorkspaceStatus): List<String> =
    when (workspace) {
        is ManagedWorkspaceStatus.Rejected -> listOf("Workspace record ${workspace.entry}: ${workspace.failure}")
        is ManagedWorkspaceStatus.Recorded ->
            listOfNotNull(
                "Workspace: ${workspace.workspace}",
                "Workspace runtime: ${workspace.runtimeArchiveSha256.text { it }}",
                "Workspace Host: ${workspaceHostText(workspace.host)}",
                workspaceProgressLine(workspace.progress),
                "Workspace dependencies: ${workspace.dependencySharing}; Gradle home: ${workspace.gradleHome}",
                "Saved dependency configuration: ${workspace.savedDependencyConfiguration.text { words(it.name) }}",
                "Workspace seed: ${workspace.seed.text { seedText(it.result) }}",
            ) + unfinishedEditLines(workspace)
    }

private fun workspaceHostText(host: Observation<LoadedApplicationHost>): String =
    host.value?.runtimeIdentity?.let { "running, version ${it.buildIdentity.version} (PID ${it.pid})" }
        ?: when (host.reason) {
            ApplicationHostFailure.DESCRIPTOR_ABSENT.name -> "not running"
            ApplicationHostFailure.PROFILE_LOCK_PRESENT.name ->
                "no endpoint advertised. A profile lock remains. Run `kast stop --workspace PATH` to verify ownership."
            ApplicationHostFailure.PROCESS_UNAVAILABLE.name ->
                "no live process found for its endpoint. Leave the endpoint in place. Stop also checks profile ownership."
            else -> couldNotTell(host.reason)
        }

private fun seedText(result: WorkspaceSeedResult): String =
    when (result) {
        WorkspaceSeedResult.NotRequested -> "not requested"
        is WorkspaceSeedResult.Seeded ->
            "from workspace ${result.donor}${affinityText(result.affinity)}${transferText(result.transfer)}"
        is WorkspaceSeedResult.SnapshotSeeded ->
            "from the saved snapshot of workspace ${result.donor}" +
                "${affinityText(result.affinity)}${transferText(result.transfer)}"
        WorkspaceSeedResult.NoEligibleDonor -> "no eligible donor"
        WorkspaceSeedResult.DonorsBusy -> "donors busy"
        is WorkspaceSeedResult.CloneFailed -> "clone failed (${words(result.stage.name)})"
        is WorkspaceSeedResult.SelectionRejected -> "selection rejected (${words(result.failure.name)})"
        is WorkspaceSeedResult.CleanupRejected -> "cleanup rejected (${words(result.failure.name)})"
    }

/** What the donor's rank saved this workspace, in the words a user reads in `kast status`. */
private fun affinityText(affinity: WorkspaceSeedAffinity): String =
    when (affinity) {
        WorkspaceSeedAffinity.SAME_WORKSPACE ->
            ", its own earlier generation: the index and the Gradle model are reused"
        WorkspaceSeedAffinity.SAME_BUILD_INPUTS -> ", same Gradle build files: library indexes are reused"
        WorkspaceSeedAffinity.SAME_REPOSITORY -> ", same Git repository: most library indexes are reused"
        WorkspaceSeedAffinity.COMPATIBLE -> ", same IDE and Gradle home only: JDK and shared library indexes are reused"
        WorkspaceSeedAffinity.UNRECORDED -> ""
    }

private fun transferText(transfer: WorkspaceSeedTransfer): String =
    when (transfer) {
        WorkspaceSeedTransfer.Cloned -> ""
        is WorkspaceSeedTransfer.Copied ->
            ", copied because the filesystem cannot clone (${words(transfer.cause.name)})"
    }

private fun hostStatusLines(host: HostedServiceStatus): List<String> =
    when (host) {
        is HostedServiceStatus.Compatible ->
            listOf("Host workspace: ${host.root}") +
                loadedHostLines(host.host, host.hostPid, host.hostedPluginVersion, "compatible")
        is HostedServiceStatus.Incompatible ->
            listOf("Host workspace: ${host.root}") +
                loadedHostLines(host.host, host.hostPid, host.hostedPluginVersion, "incompatible")
        is HostedServiceStatus.Unavailable ->
            listOf("Host workspace: ${host.root}", "Host loaded: ${couldNotTell(host.failure.name)}")
        is HostedServiceStatus.RegistryUnavailable ->
            listOf("Host registry: ${host.registryPath}", "Host loaded: ${couldNotTell(host.failure.name)}")
    }

private fun loadedHostLines(host: String, pid: Long, version: String, compatibility: String): List<String> =
    listOf("Host identity: $host (PID $pid)", "Host loaded: $version", "Compatibility: $compatibility")

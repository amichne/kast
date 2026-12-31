package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.configuration.WorkspaceDependencySharing
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.PosixFilePermissions

/** Committed records are the registry. There is no second mutable index or selected-container link. */
internal class ContainerStore(
    val root: Path,
    val platform: ContainerPlatform,
    private val seedHostProbe: WorkspaceSeedHostProbe = WorkspaceSeedHostProbe { _, _, _ ->
        WorkspaceSeedEndpoint.UNPROVEN
    },
    private val seedClone: (Path, Path, WorkspaceSeedScope) -> WorkspaceSeedClone = ::cloneWorkspaceSystem,
    private val dependencyCacheSeed: Path? = null,
) {
    val containers: Path = root.resolve("containers")
    val runtimes: Path = root.resolve("runtimes")
    val sharedGradleHome: Path = root.resolve("shared/gradle")

    /** Cheap workspace, name, and Gradle admission precedes runtime download or allocation. */
    fun admitCreation(
        request: ContainerCommand.Create,
        directory: Path,
        dependencySharing: WorkspaceDependencySharing = WorkspaceDependencySharing.DEFAULT,
    ): Refinement<AdmittedContainerCreation, ContainerFailure> = containerFiles {
        parseCreation(request, directory, dependencySharing)
    }

    internal fun admitAvailableCreation(creation: AdmittedContainerCreation): Refinement<Unit, ContainerFailure> =
        when (val all = enumerate()) {
            is Refinement.Rejected -> all
            is Refinement.Refined -> {
                val admitted = all.value.filterIsInstance<ContainerStoreEntry.Admitted>().map { it.workspace }
                when {
                    all.value.size >= MAXIMUM_CONTAINER_ENTRIES ->
                        Refinement.Rejected(ContainerFailure.CAPACITY_EXCEEDED)
                    Files.exists(creation.directory, NOFOLLOW_LINKS) ||
                        admitted.any { creation.workspace == it.workspace } ->
                        Refinement.Rejected(ContainerFailure.WORKSPACE_EXISTS)
                    admitted.any {
                        creation.name == it.name || creation.name.text == it.id.text || creation.id.text == it.name.text
                    } -> Refinement.Rejected(ContainerFailure.NAME_EXISTS)
                    else -> Refinement.Refined(Unit)
                }
            }
        }

    fun create(
        request: ContainerCommand.Create,
        directory: Path,
        runtime: AdmittedContainerRuntime,
    ): Refinement<AdmittedContainer, ContainerFailure> =
        when (val admitted = admitCreation(request, directory)) {
            is Refinement.Rejected -> admitted
            is Refinement.Refined -> create(admitted.value, runtime)
        }

    fun create(
        creation: AdmittedContainerCreation,
        runtime: AdmittedContainerRuntime,
    ): Refinement<AdmittedContainer, ContainerFailure> = withStagedCreation(creation, runtime, ::publishCreation)

    fun <T> withStagedCreation(
        creation: AdmittedContainerCreation,
        runtime: AdmittedContainerRuntime,
        publish: (StagedContainerCreation) -> Refinement<T, ContainerFailure>,
    ): Refinement<T, ContainerFailure> = containerFiles {
        val baseline =
            when (val settled = settledBaseline(root)) {
                is Refinement.Rejected -> return@containerFiles settled
                is Refinement.Refined -> settled.value
            }
        when (val private = privateContainerDirectory(containers)) {
            is Refinement.Rejected -> return@containerFiles private
            is Refinement.Refined -> Unit
        }
        val staging =
            Files.createDirectory(
                containers.resolve(".creating-${java.util.UUID.randomUUID()}"),
                PosixFilePermissions.asFileAttribute(containerDirectoryMode),
            )
        try {
            val staged =
                withGradleHome(creation, staging, dependencyCacheSeed) {
                    stageCreation(creation, runtime, staging, baseline)
                }
            when (staged) {
                is Refinement.Rejected -> staged
                is Refinement.Refined -> publish(staged.value)
            }
        } finally {
            discardStaging(staging)
        }
    }

    private fun discardStaging(staging: Path) {
        if (Files.exists(staging, NOFOLLOW_LINKS))
            Files.walk(staging).use { paths ->
                for (path in paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(path)
            }
    }

    private fun stageCreation(
        creation: AdmittedContainerCreation,
        runtime: AdmittedContainerRuntime,
        staging: Path,
        baseline: SettledBaseline,
    ): Refinement<StagedContainerCreation, ContainerFailure> {
        for (child in listOf("state/home/.gradle", "state/system", "state/log", "state/tmp", "config")) Files
            .createDirectories(staging.resolve(child), PosixFilePermissions.asFileAttribute(containerDirectoryMode))
        val admitted =
            AdmittedContainer(
                AdmittedWorkspace(
                    creation.id,
                    creation.name,
                    creation.workspace,
                    creation.directory,
                    creation.gradleHome,
                    creation.dependencySharing,
                ),
                runtime,
            )
        when (val initialized = initializeProfile(admitted, staging)) {
            is Refinement.Rejected -> return initialized
            is Refinement.Refined -> Unit
        }
        writeContainerRecord(
            staging.resolve("generation.json"),
            ContainerGenerationRecord(runtime.key, runtime.archiveSha256),
        )
        Files.writeString(
            staging.resolve("trust.xml"),
            containerTrustXml(creation.workspace),
            StandardOpenOption.CREATE_NEW,
        )
        writeContainerRecord(staging.resolve("container.json"), admitted.record())
        val complete =
            StagedContainerCreation(creation = creation, container = admitted, staging = staging, baseline = baseline)
        return when (val seeded = seedWorkspace(this, complete, seedHostProbe, seedClone)) {
            is Refinement.Rejected -> seeded
            is Refinement.Refined -> Refinement.Refined(complete)
        }
    }

    fun publishCreation(staged: StagedContainerCreation): Refinement<AdmittedContainer, ContainerFailure> =
        containerFiles {
            when (val available = admitAvailableCreation(staged.creation)) {
                is Refinement.Rejected -> return@containerFiles available
                is Refinement.Refined -> Unit
            }
            // A restore that committed since the seed was chosen would leave this workspace without its index.
            when (val current = settledBaseline(root)) {
                is Refinement.Rejected -> return@containerFiles current
                is Refinement.Refined ->
                    if (current.value != staged.baseline)
                        return@containerFiles Refinement.Rejected(ContainerFailure.BUSY)
            }
            // Only this rename publishes trust to routing; partial staging cannot be selected.
            Files.move(staged.staging, staged.creation.directory, StandardCopyOption.ATOMIC_MOVE)
            Refinement.Refined(staged.container)
        }

    fun rebuildRetiredGeneration(
        previous: AdmittedContainer,
        runtime: AdmittedContainerRuntime,
    ): Refinement<AdmittedContainer, ContainerFailure> = containerFiles {
        when (val retired = admitContainerRetirement(previous)) {
            is Refinement.Rejected -> return@containerFiles retired
            is Refinement.Refined -> Unit
        }
        if (runtime.root.parent != runtimes)
            return@containerFiles Refinement.Rejected(ContainerFailure.RUNTIME_MISMATCH)
        val generations =
            when (val owned = privateContainerDirectory(previous.directory.resolve("generations"))) {
                is Refinement.Rejected -> return@containerFiles owned
                is Refinement.Refined -> owned.value
            }
        val identity = java.util.UUID.randomUUID().toString()
        val current = AdmittedContainer(previous.owned, runtime, generations.resolve(identity))
        val staging = generations.resolve(".creating-$identity")
        when (val prepared = stageGeneration(previous, current, staging)) {
            is Refinement.Rejected -> return@containerFiles prepared
            is Refinement.Refined -> Unit
        }
        publishGeneration(previous, current, staging)
    }

    private fun publishGeneration(
        previous: AdmittedContainer,
        current: AdmittedContainer,
        staging: Path,
    ): Refinement<AdmittedContainer, ContainerFailure> {
        when (val retired = admitContainerRetirement(previous)) {
            is Refinement.Rejected -> return retired
            is Refinement.Refined -> Unit
        }
        Files.move(staging, current.profile, StandardCopyOption.ATOMIC_MOVE)
        val identity = current.profile.fileName.toString()
        val record = previous.directory.resolve(".generation-$identity")
        writeContainerRecord(
            record,
            ContainerGenerationRecord(current.runtime.key, current.runtime.archiveSha256, 2, identity),
        )
        invalidateRetiredHost(previous)
        // Retired profiles and their unresolved change evidence are retained, never erased here.
        Files.move(
            record,
            previous.directory.resolve("generation.json"),
            StandardCopyOption.ATOMIC_MOVE,
            StandardCopyOption.REPLACE_EXISTING,
        )
        return admitGeneration(previous.owned)
    }

    private fun stageGeneration(
        previous: AdmittedContainer,
        container: AdmittedContainer,
        staging: Path,
    ): Refinement<Unit, ContainerFailure> {
        Files.createDirectory(staging, PosixFilePermissions.asFileAttribute(containerDirectoryMode))
        for (child in listOf("state/home", "state/system", "state/log", "state/tmp", "config")) {
            Files.createDirectories(
                staging.resolve(child),
                PosixFilePermissions.asFileAttribute(containerDirectoryMode),
            )
        }
        return when (val initialized = initializeProfile(container, staging)) {
            is Refinement.Rejected -> initialized
            is Refinement.Refined -> seedGeneration(this, previous, container.runtime, staging, seedClone)
        }
    }

    /** The caller holds the container's preparation lock. */
    fun captureStoppedHostSnapshot(container: AdmittedContainer) =
        captureStoppedHostSnapshot(this, container, seedHostProbe, seedClone.scoped(WorkspaceSeedScope.INDEX))

    /** Never infer a retired identity from a progress file. A repeated stop retains the original generation proof. */
    fun recordRetirement(
        container: AdmittedContainer,
        beforeShutdown: RetiringHost = RetiringHost.Unproven,
    ): Refinement<Unit, ContainerFailure> = containerFiles {
        val destination = container.directory.resolve("generation-retirement.json")
        if (!Files.notExists(destination, NOFOLLOW_LINKS)) {
            when (val existing = readContainerRetirement(destination)) {
                is Refinement.Rejected -> return@containerFiles existing
                is Refinement.Refined ->
                    if (beforeShutdown == RetiringHost.Unproven && existing.value == retirementBinding(container))
                        return@containerFiles Refinement.Refined(Unit)
            }
        }
        val temporary = container.directory.resolve(".retirement-${java.util.UUID.randomUUID()}")
        writeContainerRecord(temporary, retirementBinding(container))
        invalidateRetiredHost(container)
        Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        recordRetiredHost(container, beforeShutdown)
        Refinement.Refined(Unit)
    }

    private fun initializeProfile(container: AdmittedContainer, staging: Path): Refinement<Unit, ContainerFailure> {
        val launch =
            when (val selected = SelectedIdeInstallation.resolve(container.runtime.home)) {
                is SelectedIdeLaunch.Unavailable -> return Refinement.Rejected(ContainerFailure.RUNTIME_MISMATCH)
                is SelectedIdeLaunch.Resolved -> selected
            }
        val stagedPlugins =
            when (val selected = SelectedIdeInstallation.pluginRoot(launch, staging.resolve("state/home"))) {
                is Refinement.Rejected -> return Refinement.Rejected(ContainerFailure.RUNTIME_MISMATCH)
                is Refinement.Refined -> selected.value.value
            }
        when (val copied = copyPlugins(container.runtime.plugins, stagedPlugins)) {
            is Refinement.Rejected -> return copied
            is Refinement.Refined -> Unit
        }
        val plugins = container.profile.resolve(staging.relativize(stagedPlugins))
        val target =
            when (val parsed = SelectedIdeInstallation.admitPluginTarget(plugins.toString(), container.home)) {
                is Refinement.Rejected -> return Refinement.Rejected(ContainerFailure.RUNTIME_MISMATCH)
                is Refinement.Refined -> parsed.value
            }
        writeContainerRecord(
            staging.resolve("config/selected-ide.json"),
            SelectedIdeInstallation.recordInstalledHostTarget(launch, target),
        )
        val trust = stagedPlugins.parent.resolve("options/trusted-paths.xml")
        Files.createDirectories(trust.parent)
        val durableTrust = container.directory.resolve("trust.xml")
        val grant =
            if (!Files.notExists(container.directory, NOFOLLOW_LINKS)) {
                when (val admitted = admitContainerTrust(durableTrust, container.workspace)) {
                    is Refinement.Rejected -> return admitted
                    is Refinement.Refined -> Files.readString(durableTrust)
                }
            } else containerTrustXml(container.workspace)
        Files.writeString(trust, grant, StandardOpenOption.CREATE_NEW)
        writeContainerRecord(staging.resolve("state/gradle-home.json"), gradleHomeRecord(container))
        Files.writeString(
            staging.resolve("config/environment"),
            containerConfiguration(container),
            StandardOpenOption.CREATE_NEW,
        )
        return Refinement.Refined(Unit)
    }

    private fun gradleHomeRecord(container: AdmittedContainer) =
        io.github.amichne.kast.distribution.managed.ManagedHeadlessGradleHome(
            container.gradleHome.toString(),
            sharedDependencies = container.gradleHome == sharedGradleHome,
            javaHome = SharedJdkStore(this).javaHome(container.runtime)?.toString(),
        )

    private fun copyPlugins(source: Path, destination: Path): Refinement<Unit, ContainerFailure> {
        Files.walk(source).use { paths ->
            for (path in paths.toList()) {
                val target = destination.resolve(source.relativize(path))
                when {
                    Files.isDirectory(path, NOFOLLOW_LINKS) -> Files.createDirectories(target)
                    Files.isRegularFile(path, NOFOLLOW_LINKS) -> Files.copy(path, target)
                    else -> return Refinement.Rejected(ContainerFailure.INVALID_ARCHIVE)
                }
            }
        }
        return Refinement.Refined(Unit)
    }
}

private fun ContainerStore.parseCreation(
    request: ContainerCommand.Create,
    directory: Path,
    dependencySharing: WorkspaceDependencySharing,
): Refinement<AdmittedContainerCreation, ContainerFailure> {
    val workspace = Path.of(request.root ?: directory.toString()).toRealPath()
    if (!validWorkspace(workspace) || !Files.isDirectory(workspace))
        return Refinement.Rejected(ContainerFailure.INVALID_WORKSPACE)
    val id = ContainerId.forWorkspace(workspace)
    val defaultName =
        workspace.fileName.toString().replace(Regex("(?:[^A-Za-z0-9._-])"), "-").take(DEFAULT_NAME_CHARACTERS)
    val name =
        when (
            val parsed = ContainerName.parse(request.name ?: "c-$defaultName-${id.text.take(DEFAULT_ID_CHARACTERS)}")
        ) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    val destination = containers.resolve(id.text)
    val gradle =
        if (request.gradleHome == null) defaultGradleHome(destination, dependencySharing)
        else
            when (val admitted = admitExplicitGradleHome(Path.of(request.gradleHome), dependencySharing)) {
                is Refinement.Rejected -> return admitted
                is Refinement.Refined -> admitted.value
            }
    val creation = AdmittedContainerCreation(id, name, workspace, destination, gradle, dependencySharing)
    return when (val available = admitAvailableCreation(creation)) {
        is Refinement.Rejected -> available
        is Refinement.Refined -> Refinement.Refined(creation)
    }
}

internal const val MAXIMUM_CONTAINER_ENTRIES = 1024

/**
 * A configured Gradle home that does not exist yet, as on a fresh machine, is a typed rejection. A shared workspace may
 * name the store's own shared Gradle home, as the Cloud session profile does: that is the default it would get, so it
 * is admitted as that default and not as an external home.
 */
private fun ContainerStore.admitExplicitGradleHome(
    requested: Path,
    sharing: WorkspaceDependencySharing,
): Refinement<Path, ContainerFailure> {
    val gradle =
        requested.takeIf { Files.isDirectory(it) }?.toRealPath()
            ?: return Refinement.Rejected(ContainerFailure.INVALID_GRADLE_HOME)
    val admitted =
        when (sharing) {
            WorkspaceDependencySharing.SHARED -> gradle == sharedGradleHome || validExternalGradle(gradle)
            WorkspaceDependencySharing.PRIVATE -> validExternalGradle(gradle)
        }
    return if (admitted) Refinement.Refined(gradle) else Refinement.Rejected(ContainerFailure.INVALID_GRADLE_HOME)
}

internal fun ContainerStore.defaultGradleHome(directory: Path, sharing: WorkspaceDependencySharing): Path =
    when (sharing) {
        WorkspaceDependencySharing.PRIVATE -> directory.resolve("state/home/.gradle")
        WorkspaceDependencySharing.SHARED -> sharedGradleHome
    }

private const val DEFAULT_NAME_CHARACTERS = 48
private const val DEFAULT_ID_CHARACTERS = 8

internal fun ((Path, Path, WorkspaceSeedScope) -> WorkspaceSeedClone).scoped(
    scope: WorkspaceSeedScope
): (Path, Path) -> WorkspaceSeedClone = { source, destination -> this(source, destination, scope) }

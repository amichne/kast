package io.github.amichne.kast.distribution.cli

import com.github.ajalt.clikt.core.Context
import com.github.ajalt.clikt.core.subcommands
import com.github.ajalt.clikt.parameters.options.flag
import com.github.ajalt.clikt.parameters.options.multiple
import com.github.ajalt.clikt.parameters.options.option
import com.github.ajalt.clikt.parameters.options.required
import com.github.ajalt.clikt.parameters.types.path
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.FilesystemCanonicalRootDiscovery
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import kotlin.system.exitProcess

internal fun workspaceIndexCommand(): ManagementNode =
    object : ManagementNode("index") {
            override fun selection(): ManagementCommand? = null

            override fun help(context: Context) =
                "Move a settled workspace index between machines. `export` writes one file from a stopped Host; " +
                    "`import` makes new workspaces with the same IDE, store, and Gradle home start from it."
        }
        .subcommands(IndexExportCommand(), IndexImportCommand())

private abstract class IndexNode(name: String) : ManagementNode(name) {
    private val workspace by
        option("--workspace", help = "Select the Gradle workspace. The default is the current directory.").path()
    protected val json by option("--json", help = "Print one typed result.").flag()

    protected fun selectedWorkspace(): IndexWorkspace =
        when (val directory = workspace) {
            null -> IndexWorkspace.Current
            else -> IndexWorkspace.Explicit(directory)
        }
}

private class IndexExportCommand : IndexNode("export") {
    private val output by option("--output", help = "Write the index artifact to this file.").path().required()

    private val includeProject by
        option("--include-project", help = "Include the private Gradle model for checkouts with matching build inputs.")
            .flag()

    /** Only the producer of a baseline uses it, because its layers give these files the same times. */
    private val contentTimes by
        option(
                "--content-times",
                help = "Time the library files beneath this Gradle home directory by content.",
                hidden = true,
            )
            .multiple()

    override fun help(context: Context) =
        "Stop the workspace Host, then write its settled index storage to one portable file."

    override fun selection() =
        ManagementCommand.IndexExport(
            output = output,
            workspace = selectedWorkspace(),
            json = json,
            terms =
                IndexExportTerms(
                    scope = if (includeProject) WorkspaceSeedScope.WORKSPACE else WorkspaceSeedScope.INDEX,
                    times =
                        if (contentTimes.isEmpty()) ExportedLibraryTimes.AsOnDisk
                        else ExportedLibraryTimes.OfContent(contentTimes),
                ),
        )
}

private class IndexImportCommand : IndexNode("import") {
    private val input by option("--input", help = "Read the index artifact from this file.").path().required()

    override fun help(context: Context) =
        "Install an exported index; a workspace prepared afterward starts from it. Import before the first query."

    override fun selection() = ManagementCommand.IndexImport(input, selectedWorkspace(), json)
}

internal fun executeIndexExport(root: Path, command: ManagementCommand.IndexExport, environment: Map<String, String>) {
    val session = OwnedChildSession()
    val outcome =
        when (val selected = selectIndexStore(root)) {
            is Refinement.Rejected -> WorkspaceIndexExport.Rejected(IndexExportFailure.Workspace(selected.failure))
            is Refinement.Refined -> {
                val store = selected.value.store
                when (val owned = indexWorkspaceRoot(command.workspace).flatMapWorkspace(store)) {
                    is Refinement.Rejected -> WorkspaceIndexExport.Rejected(IndexExportFailure.Workspace(owned.failure))
                    is Refinement.Refined ->
                        exportWorkspaceIndex(
                            store = store,
                            owned = owned.value,
                            output = command.output.toAbsolutePath(),
                            terms = command.terms,
                        ) {
                            shutdownContainerHost(it, environment, session)
                        }
                }
            }
        }
    if (command.json) println(managementJson.encodeToString<WorkspaceIndexExport>(outcome))
    else
        when (outcome) {
            is WorkspaceIndexExport.Exported -> println(indexExportReport(outcome))
            is WorkspaceIndexExport.Rejected ->
                System.err.println("kast: index export: ${indexExportFailure(outcome.failure)}")
        }
    when (outcome) {
        is WorkspaceIndexExport.Exported -> Unit
        is WorkspaceIndexExport.Rejected -> exitProcess(indexExportExit(outcome.failure))
    }
}

internal fun executeIndexImport(root: Path, command: ManagementCommand.IndexImport, environment: Map<String, String>) {
    val outcome =
        when (val selected = selectIndexStore(root)) {
            is Refinement.Rejected -> WorkspaceIndexImport.StoreRejected(selected.failure)
            is Refinement.Refined ->
                when (
                    val gradleHome =
                        importGradleHome(selected.value, indexWorkspaceRoot(command.workspace), environment)
                ) {
                    is Refinement.Rejected -> WorkspaceIndexImport.StoreRejected(gradleHome.failure)
                    is Refinement.Refined ->
                        importWorkspaceIndex(
                            selected.value.store,
                            selected.value.product.runtime,
                            gradleHome.value,
                            command.input.toAbsolutePath(),
                        )
                }
        }
    if (command.json) println(managementJson.encodeToString<WorkspaceIndexImport>(outcome))
    else
        when (outcome) {
            is WorkspaceIndexImport.Installed -> println(indexImportReport(outcome))
            is WorkspaceIndexImport.Mismatched,
            is WorkspaceIndexImport.NotFound,
            WorkspaceIndexImport.Busy,
            WorkspaceIndexImport.Occupied,
            is WorkspaceIndexImport.Defective,
            is WorkspaceIndexImport.StoreRejected ->
                System.err.println("kast: index import: ${indexImportFailure(outcome)}")
        }
    when (outcome) {
        is WorkspaceIndexImport.Installed -> Unit
        is WorkspaceIndexImport.Mismatched,
        is WorkspaceIndexImport.NotFound,
        WorkspaceIndexImport.Busy,
        WorkspaceIndexImport.Occupied,
        is WorkspaceIndexImport.Defective -> exitProcess(1)
        is WorkspaceIndexImport.StoreRejected -> exitProcess(outcome.failure.exit)
    }
}

/** The installed product and the workspace store beside it, which every index path is relative to. */
internal class IndexStore(val product: InstalledProductRuntime, val store: ContainerStore)

internal fun selectIndexStore(root: Path): Refinement<IndexStore, ContainerFailure> =
    when (val product = InstalledProductRuntime.admit(selectedInstallation(root).version.path)) {
        is Refinement.Rejected -> product
        is Refinement.Refined ->
            when (val current = product.value.admitCurrent()) {
                is Refinement.Rejected -> current
                is Refinement.Refined ->
                    Refinement.Refined(
                        IndexStore(
                            product.value,
                            ContainerStore(product.value.workspaceStore, product.value.runtime.manifest.platform),
                        )
                    )
            }
    }

internal fun indexWorkspaceRoot(workspace: IndexWorkspace): Refinement<CanonicalRoot, ContainerFailure> {
    val directory =
        when (workspace) {
            IndexWorkspace.Current -> Path.of("").toAbsolutePath()
            is IndexWorkspace.Explicit -> workspace.directory.toAbsolutePath()
        }
    return when (val discovered = FilesystemCanonicalRootDiscovery.discover(directory)) {
        is CanonicalRootDiscovery.Rejected -> Refinement.Rejected(ContainerFailure.INVALID_WORKSPACE)
        is CanonicalRootDiscovery.Discovered -> Refinement.Refined(discovered.root)
    }
}

private fun Refinement<CanonicalRoot, ContainerFailure>.flatMapWorkspace(
    store: ContainerStore
): Refinement<AdmittedWorkspace, ContainerFailure> =
    when (this) {
        is Refinement.Rejected -> this
        is Refinement.Refined -> store.workspace(value.path)
    }

/**
 * The Gradle home a workspace prepared after the import would record: the same configuration and admission that
 * workspace creation uses. A workspace that already exists keeps its recorded Gradle home.
 */
internal fun importGradleHome(
    selected: IndexStore,
    root: Refinement<CanonicalRoot, ContainerFailure>,
    environment: Map<String, String>,
): Refinement<Path, ContainerFailure> {
    val workspace =
        when (root) {
            is Refinement.Rejected -> return root
            is Refinement.Refined -> root.value.path
        }
    val configuration =
        when (val parsed = containerPreparationConfiguration(selected.product.installation, workspace, environment)) {
            is Refinement.Rejected -> return parsed
            is Refinement.Refined -> parsed.value
        }
    val gradle = configuration.launchEnvironment().variables["GRADLE_USER_HOME"]
    val creation =
        selected.store.admitCreation(
            ContainerCommand.Create(null, workspace.toString(), gradle, false),
            workspace,
            configuration.workspaceDependencySharing,
        )
    return when (creation) {
        is Refinement.Refined -> Refinement.Refined(creation.value.gradleHome)
        is Refinement.Rejected ->
            if (creation.failure != ContainerFailure.WORKSPACE_EXISTS) creation
            else
                when (val existing = selected.store.workspace(workspace)) {
                    is Refinement.Rejected -> existing
                    is Refinement.Refined -> Refinement.Refined(existing.value.gradleHome)
                }
    }
}

internal fun indexExportReport(outcome: WorkspaceIndexExport.Exported): String =
    "Exported the settled index of workspace ${outcome.manifest.donor} to ${outcome.artifact}.\n" +
        (outcome.manifest.project?.let { "Included the saved Gradle model for ${it.root}.\n" }
            ?: "Index storage only.\n") +
        "Restore it before the first query: kast index import --input ${outcome.artifact}\n" +
        "It applies where the store is ${outcome.manifest.storeRoot} and the Gradle home is " +
        "${outcome.manifest.gradleHome}."

internal fun indexExportFailure(failure: IndexExportFailure): String =
    when (failure) {
        is IndexExportFailure.Workspace ->
            "${failure.failure}; the workspace was not admitted. Export needs a workspace that a query or " +
                "kast workspace wait prepared, and no running request in it"
        is IndexExportFailure.Retirement -> "${failure.failure}; the workspace Host did not stop"
        is IndexExportFailure.NotSettled ->
            "NOT_SETTLED (${failure.failure}); the last Host saved no complete index; " +
                "run kast workspace wait, then export again"
        IndexExportFailure.HostRunning -> "HOST_RUNNING; the IDE still holds its configuration lock"
        IndexExportFailure.RecordsUnavailable ->
            "RECORDS_UNAVAILABLE; could not detach cached file contents with the workspace IDE"
        IndexExportFailure.Unwritable -> "UNWRITABLE; the output file could not be written"
    }

private fun indexExportExit(failure: IndexExportFailure): Int =
    when (failure) {
        is IndexExportFailure.Workspace -> failure.failure.exit
        is IndexExportFailure.Retirement -> failure.failure.exit
        is IndexExportFailure.NotSettled,
        IndexExportFailure.HostRunning,
        IndexExportFailure.RecordsUnavailable,
        IndexExportFailure.Unwritable -> 1
    }

internal fun indexImportReport(outcome: WorkspaceIndexImport.Installed): String =
    "Installed the index exported by workspace ${outcome.donor}. " +
        "A workspace prepared from now on starts from it; one that is already prepared keeps its own index."

internal fun indexImportFailure(outcome: WorkspaceIndexImport): String =
    when (outcome) {
        is WorkspaceIndexImport.Installed -> "INSTALLED"
        is WorkspaceIndexImport.Mismatched ->
            buildString {
                append("MISMATCHED; the artifact applies to other paths or another IDE distribution")
                for (mismatch in outcome.mismatches) {
                    append("\n  ")
                    when (mismatch) {
                        is IndexMismatch.Storage ->
                            append(
                                "IDE: artifact ${storageText(mismatch.artifact)}, here ${storageText(mismatch.local)}"
                            )
                        is IndexMismatch.StoreRoot ->
                            append("workspace store: artifact ${mismatch.artifact}, here ${mismatch.local}")
                        is IndexMismatch.GradleHome ->
                            append("Gradle home: artifact ${mismatch.artifact}, here ${mismatch.local}")
                    }
                }
            }
        is WorkspaceIndexImport.NotFound ->
            "NOT_FOUND; no file exists at ${outcome.input}; pass the path that kast index export wrote"
        WorkspaceIndexImport.Busy -> "BUSY; another workspace is seeding from the snapshot; retry"
        WorkspaceIndexImport.Occupied -> "OCCUPIED; this machine has a saved index, and it stays"
        is WorkspaceIndexImport.Defective -> "DEFECTIVE (${outcome.defect}); nothing was installed"
        is WorkspaceIndexImport.StoreRejected -> "${outcome.failure.name}; nothing was installed"
    }

private fun storageText(storage: IndexStorage): String =
    "${storage.platform.publicName} ${storage.platformBuild} (${storage.distributionSha256.take(DIGEST_PREFIX_CHARS)})"

private const val DIGEST_PREFIX_CHARS = 12

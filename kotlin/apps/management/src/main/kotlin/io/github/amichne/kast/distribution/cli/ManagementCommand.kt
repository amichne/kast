package io.github.amichne.kast.distribution.cli

import java.nio.file.InvalidPathException
import java.nio.file.Path

internal sealed interface ManagementCommand {
    /** Opaque argv. Only the JVM public command owner interprets semantic options. */
    data class PublicQuery(val arguments: List<String>) : ManagementCommand

    data class Status(val json: Boolean, val scope: WorkspaceScope = WorkspaceScope.Current) : ManagementCommand

    data class Config(val workspace: Path, val action: WorkspaceConfigAction, val json: Boolean) : ManagementCommand

    data class Stop(val scope: WorkspaceScope, val json: Boolean) : ManagementCommand

    /** Stops one workspace's Host and writes its settled index storage to [output]. */
    data class IndexExport(
        val output: Path,
        val workspace: IndexWorkspace,
        val json: Boolean,
        val scope: WorkspaceSeedScope = WorkspaceSeedScope.INDEX,
    ) : ManagementCommand

    /** Installs an index artifact as the seed snapshot that new workspaces start from. */
    data class IndexImport(val input: Path, val workspace: IndexWorkspace, val json: Boolean) : ManagementCommand

    data object Version : ManagementCommand

    /** Exports the canonical Kast agent skill; each agent installs the Kast plugin with its own commands. */
    data class InstallSkill(val output: String?, val json: Boolean) : ManagementCommand

    data class Versions(val json: Boolean) : ManagementCommand

    data class Upgrade(
        val request: BuildRequest = BuildRequest.RecordedPolicy,
        val dryRun: Boolean = false,
        val json: Boolean = false,
    ) : ManagementCommand

    data object Uninstall : ManagementCommand

    data class ForceUninstall(val json: Boolean) : ManagementCommand

    data object Help : ManagementCommand
}

internal enum class DestinationFailure {
    HOME_INVALID,
    XDG_RELATIVE,
    DESTINATION_UNWRITABLE,
    FOREIGN_ENTRY,
}

internal sealed interface DestinationSelection {
    data class Selected(val executable: Path, val onPath: Boolean) : DestinationSelection

    data class Rejected(val failure: DestinationFailure) : DestinationSelection
}

/** Pure policy; the installer separately checks actual directory ownership and write access. */
@Suppress("CognitiveComplexMethod")
internal fun selectDestination(home: String, xdgConfigHome: String?, path: String?): DestinationSelection {
    val homePath =
        try {
            Path.of(home)
        } catch (_: InvalidPathException) {
            return DestinationSelection.Rejected(DestinationFailure.HOME_INVALID)
        }
    if (!homePath.isAbsolute || homePath.normalize() != homePath)
        return DestinationSelection.Rejected(DestinationFailure.HOME_INVALID)
    val directory =
        if (xdgConfigHome.isNullOrEmpty()) homePath.resolve(".local/bin")
        else {
            val candidate =
                try {
                    Path.of(xdgConfigHome)
                } catch (_: InvalidPathException) {
                    return DestinationSelection.Rejected(DestinationFailure.XDG_RELATIVE)
                }
            if (!candidate.isAbsolute || candidate.normalize() != candidate)
                return DestinationSelection.Rejected(DestinationFailure.XDG_RELATIVE)
            candidate
        }
    val onPath =
        path?.split(':')?.any { raw ->
            raw.isNotEmpty() &&
                try {
                    Path.of(raw).toAbsolutePath().normalize() == directory
                } catch (_: InvalidPathException) {
                    false
                }
        } ?: false
    return DestinationSelection.Selected(directory.resolve("kast"), onPath)
}

/** The one workspace an index command reads or prepares for. Index commands never act on every workspace. */
internal sealed interface IndexWorkspace {
    data object Current : IndexWorkspace

    data class Explicit(val directory: Path) : IndexWorkspace
}

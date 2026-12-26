package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.managed.InstalledHostPluginTarget
import io.github.amichne.kast.distribution.managed.SelectedIdeInstallation
import io.github.amichne.kast.distribution.managed.SelectedIdeLaunch
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path

/** The runtime may already be gone. Only check the recorded IDE profile inside its private HOME. */
internal fun admitRemovalProfile(home: Path): Refinement<Unit, ContainerFailure> {
    val _ = requireWorkspaceRemoval(admitPrivateContainerDirectory(home))
    val profile = ContainerProfileRoot.of(home.parent.parent)
    val launch = requireWorkspaceRemoval(readContainerRecord<SelectedIdeLaunch>(profile.selectedIde))
    if (launch !is SelectedIdeLaunch.Resolved) return Refinement.Rejected(ContainerFailure.INVALID_RECORD)
    val target = launch.hostPluginTarget
    if (target !is InstalledHostPluginTarget.Recorded) return Refinement.Rejected(ContainerFailure.INVALID_RECORD)
    val plugins = SelectedIdeInstallation.recordedPluginRoot(target, home)
    if (plugins !is Refinement.Refined) return Refinement.Rejected(ContainerFailure.FOREIGN_STATE)
    val lock = plugins.value.value.parent.resolve(".lock")
    return if (Files.notExists(lock, NOFOLLOW_LINKS)) Refinement.Refined(Unit)
    else Refinement.Rejected(ContainerFailure.PROFILE_LOCK_UNPROVEN)
}

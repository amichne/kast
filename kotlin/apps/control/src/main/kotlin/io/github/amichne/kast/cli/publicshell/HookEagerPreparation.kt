package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.cli.direct.InstalledClientBinding
import io.github.amichne.kast.cli.direct.InstalledToolAdmission
import io.github.amichne.kast.distribution.cli.SessionPreparationTrust
import io.github.amichne.kast.distribution.cli.sessionPreparationTrust
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.kernel.Refinement
import java.io.File
import java.io.IOException
import java.nio.file.Path

/** What a session-start hook did about preparation. Only an already trusted root starts in the background. */
internal enum class HookEagerPreparation {
    /** An earlier query trusted this root; its preparation now runs in the background. */
    STARTED_WORKSPACE,
    /** An earlier query trusted this worktree's checkout; its preparation now runs in the background. */
    STARTED_WORKTREE,
    /** No earlier query trusted this root, or no verified installation runs this hook. */
    PASSIVE,
    /** The root is trusted, but the background preparation process did not start. */
    LAUNCH_FAILED,
}

/**
 * What a session hook knows and does about one root. [start] begins background preparation only where an earlier query
 * trusted the root or its worktree's checkout.
 */
internal class SessionPreparation(
    val trust: (CanonicalRoot) -> SessionPreparationTrust,
    val start: (CanonicalRoot) -> HookEagerPreparation,
)

/** The explicit preparation command a trusted root runs, detached from the hook. */
internal fun eagerPreparationCommand(executable: Path, root: CanonicalRoot): List<String> =
    listOf(
        executable.toString(),
        "--internal-entrypoint=query",
        "workspace",
        "wait",
        "--workspace",
        root.path.toString(),
    )

/** Reads the trust that an earlier query gave to [root]. Without a verified installation there is none. */
internal fun sessionTrust(
    installed: Refinement<InstalledClientBinding, *>,
    root: CanonicalRoot,
): SessionPreparationTrust =
    when (installed) {
        is Refinement.Rejected -> SessionPreparationTrust.UNTRUSTED
        is Refinement.Refined -> sessionPreparationTrust(installed.value.installation, root.path)
    }

/** The installed hook's eager step; the binding comes from the hook's own configuration owner. */
internal fun eagerPreparation(
    installed: Refinement<InstalledClientBinding, *>,
    root: CanonicalRoot,
): HookEagerPreparation {
    val binding =
        when (installed) {
            is Refinement.Rejected -> return HookEagerPreparation.PASSIVE
            is Refinement.Refined -> installed.value
        }
    if (binding.observe() != InstalledToolAdmission.AVAILABLE) return HookEagerPreparation.PASSIVE
    return eagerPreparation(binding.installation, root, ::sessionPreparationTrust, ::launchDetached)
}

internal fun eagerPreparation(
    installation: Path,
    root: CanonicalRoot,
    trust: (Path, Path) -> SessionPreparationTrust,
    launch: (List<String>) -> Boolean,
): HookEagerPreparation {
    val started =
        when (trust(installation, root.path)) {
            SessionPreparationTrust.UNTRUSTED -> return HookEagerPreparation.PASSIVE
            SessionPreparationTrust.TRUSTED_WORKSPACE -> HookEagerPreparation.STARTED_WORKSPACE
            SessionPreparationTrust.TRUSTED_WORKTREE -> HookEagerPreparation.STARTED_WORKTREE
        }
    // The Control executable, which the public `kast` copies; `bin/kast` is the private installer script.
    val command = eagerPreparationCommand(InstallationLayout.of(installation).payload.managementExecutable, root)
    return if (launch(command)) started else HookEagerPreparation.LAUNCH_FAILED
}

/** The child owns no pipe of the hook's, so the agent reads the hook's reply without waiting for preparation. */
private fun launchDetached(command: List<String>): Boolean =
    try {
        ProcessBuilder(command)
            .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
        true
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

package io.github.amichne.kast.cli

import io.github.amichne.kast.distribution.version.MANAGEMENT_VERSION
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.KastPluginVersion
import kotlin.system.exitProcess

/** Private installer entry. It reports the version of this Control build and admits no other command. */
fun main(args: Array<String>) {
    val exit = privateInstallerCommand(args.toList())
    when (exit) {
        is InstallerExit.Version -> println(exit.text)
        is InstallerExit.Rejected -> System.err.println(exit.exit.document.value)
    }
    exitProcess(exit.code)
}

internal sealed interface InstallerExit {
    val code: Int

    data class Version(val version: KastPluginVersion) : InstallerExit {
        override val code: Int = 0

        /** The one line that names the product version and the IDE plugin that carries it. */
        val text: String
            get() = "kast ${version.value} (IntelliJ plugin)"
    }

    data class Rejected(val exit: CliExit.BoundaryRejected) : InstallerExit {
        override val code: Int = exit.code
    }
}

internal fun privateInstallerCommand(args: List<String>, version: String = MANAGEMENT_VERSION): InstallerExit =
    if (args == listOf("--version")) installedVersion(version)
    else rejected(CliBoundaryExitStatus.USAGE, "unsupported-private-installer-command")

private fun installedVersion(raw: String): InstallerExit =
    when (val version = KastPluginVersion.parse(raw)) {
        is Refinement.Refined -> InstallerExit.Version(version.value)
        is Refinement.Rejected -> rejected(CliBoundaryExitStatus.BOOTSTRAP, "product-version-invalid")
    }

private fun rejected(status: CliBoundaryExitStatus, reason: String): InstallerExit =
    InstallerExit.Rejected(boundaryExit(status, reason))

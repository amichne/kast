package io.github.amichne.kast.distribution.managed

import io.github.amichne.kast.platform.filesystem.HostLaunchFiles
import java.nio.file.Files
import java.nio.file.Path

/** The native libraries and fonts a Linux runtime carries for a host without desktop packages. */
internal sealed interface ManagedLinuxSupport {
    /** A macOS runtime, or a Linux runtime without bundled support, uses the host's own libraries. */
    data object Absent : ManagedLinuxSupport

    /**
     * The bundled fontconfig 2.13.1 resolves a relative font directory, `prefix="relative"` included, against the
     * process working directory. The Host therefore reads a private configuration that names the bundled fonts by
     * absolute path; without it the JBR finds no font and every build view fails with `Fontconfig head is null`.
     */
    class Bundled(support: Path, state: Path) : ManagedLinuxSupport {
        val libraries: Path = support.resolve("lib")
        val fontConfiguration: Path = HostLaunchFiles(state).fontConfiguration
        val fontConfigurationContent: String =
            "<fontconfig><dir>${xmlText(support.resolve("fonts").toString())}</dir>" +
                "<cachedir prefix=\"xdg\">fontconfig</cachedir></fontconfig>\n"
    }

    companion object {
        fun select(runtime: ManagedHeadlessInstallation): ManagedLinuxSupport =
            when (runtime.launch.layout) {
                SelectedIdeLayout.MACOS_BUNDLE -> Absent
                SelectedIdeLayout.LINUX_DIRECTORY -> {
                    val support =
                        runtime.state.fileSystem.getPath(runtime.launch.home).resolve("lib/kast-linux-support")
                    if (Files.isDirectory(support)) Bundled(support, runtime.state) else Absent
                }
            }

        private fun xmlText(value: String): String =
            value.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
    }
}

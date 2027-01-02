package io.github.amichne.kast.platform.filesystem

import io.github.amichne.kast.distribution.contract.HostExitRecord
import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.io.StringReader
import java.io.UncheckedIOException
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.StandardOpenOption.APPEND
import java.nio.file.StandardOpenOption.CREATE
import java.nio.file.StandardOpenOption.TRUNCATE_EXISTING
import java.nio.file.StandardOpenOption.WRITE

sealed interface FontConfiguration {
    data object Absent : FontConfiguration

    class Bundled(val content: String) : FontConfiguration
}

enum class LaunchReadFailure {
    INVALID,
    UNAVAILABLE,
}

enum class LaunchWrite {
    READY,
    FAILED,
}

/** Launch files belong to one previously admitted private state directory. */
class HostLaunchFiles(private val state: Path) {
    val options: Path = state.resolve("host.vmoptions")
    val fontConfiguration: Path = state.resolve("fonts.conf")
    val launcherLog: Path = state.resolve("launcher.log")

    /** A surviving exit record belongs to the launch that follows. Any failed write prevents spawn. */
    fun write(vmOptions: String, fonts: FontConfiguration, diagnostic: String): LaunchWrite =
        try {
            Files.writeString(options, vmOptions, CREATE, WRITE, TRUNCATE_EXISTING, NOFOLLOW_LINKS)
            when (fonts) {
                FontConfiguration.Absent -> Unit
                is FontConfiguration.Bundled ->
                    Files.writeString(
                        fontConfiguration,
                        fonts.content,
                        CREATE,
                        WRITE,
                        TRUNCATE_EXISTING,
                        NOFOLLOW_LINKS,
                    )
            }
            Files.deleteIfExists(HostExitRecord.path(state))
            discardGlobalModelCache()
            Files.writeString(launcherLog, diagnostic, CREATE, APPEND, NOFOLLOW_LINKS)
            LaunchWrite.READY
        } catch (_: IOException) {
            LaunchWrite.FAILED
        } catch (_: UncheckedIOException) {
            LaunchWrite.FAILED
        } catch (_: SecurityException) {
            LaunchWrite.FAILED
        }

    /**
     * Removes only the marker. IntelliJ still connects to the socket that `.port` names before it starts, so a Host in
     * another PID namespace keeps its profile.
     */
    fun settle(marker: HostProcessMarker, profile: Path): LaunchWrite =
        try {
            when (marker) {
                HostProcessMarker.ABSENT -> Unit
                HostProcessMarker.EXITED_WRITER -> {
                    Files.deleteIfExists(HostProcessMarker.path(profile))
                    record(marker)
                }
                HostProcessMarker.POSSIBLE_WRITER,
                HostProcessMarker.UNREADABLE -> record(marker)
            }
            LaunchWrite.READY
        } catch (_: IOException) {
            LaunchWrite.FAILED
        } catch (_: SecurityException) {
            LaunchWrite.FAILED
        }

    private fun record(marker: HostProcessMarker) {
        Files.writeString(launcherLog, "host_process_marker=${marker.name}\n", CREATE, APPEND, NOFOLLOW_LINKS)
    }

    /**
     * IntelliJ writes its SDK table to the settings only when it stops, but it writes this cache while it runs. After a
     * kill, the cache holds the managed SDK and the settings do not. IntelliJ then removes the SDK while the project
     * imports, and each later start fails too. Without the cache, IntelliJ reads the settings before it registers the
     * SDK.
     */
    private fun discardGlobalModelCache() {
        val cache = state.resolve("system/global-model-cache")
        if (Files.notExists(cache, NOFOLLOW_LINKS)) return
        Files.walk(cache).use { files -> files.sorted(Comparator.reverseOrder()).forEach(Files::delete) }
    }

    companion object {
        private const val MAXIMUM_OPTIONS_BYTES = 65_536
        private const val MAXIMUM_PRODUCT_BYTES = 1_048_576

        fun product(path: Path): Refinement<String, LaunchReadFailure> =
            try {
                // The selected IDE may have linked product metadata. Options files have a stricter admission below.
                val bytes = Files.newInputStream(path).use { it.readNBytes(MAXIMUM_PRODUCT_BYTES + 1) }
                if (bytes.size > MAXIMUM_PRODUCT_BYTES) Refinement.Rejected(LaunchReadFailure.INVALID)
                else Refinement.Refined(bytes.decodeToString())
            } catch (_: IOException) {
                Refinement.Rejected(LaunchReadFailure.UNAVAILABLE)
            } catch (_: SecurityException) {
                Refinement.Rejected(LaunchReadFailure.UNAVAILABLE)
            }

        fun privateOptions(path: Path): Refinement<List<String>, LaunchReadFailure> =
            if (Files.notExists(path, NOFOLLOW_LINKS)) Refinement.Refined(emptyList()) else options(path)

        fun options(path: Path): Refinement<List<String>, LaunchReadFailure> =
            try {
                if (path.toRealPath() != path || !Files.isRegularFile(path, NOFOLLOW_LINKS)) {
                    Refinement.Rejected(LaunchReadFailure.INVALID)
                } else {
                    val bytes =
                        Files.newInputStream(path, NOFOLLOW_LINKS).use { it.readNBytes(MAXIMUM_OPTIONS_BYTES + 1) }
                    if (bytes.size > MAXIMUM_OPTIONS_BYTES) Refinement.Rejected(LaunchReadFailure.INVALID)
                    else
                        Refinement.Refined(
                            StringReader(bytes.decodeToString(throwOnInvalidSequence = true)).buffered().readLines()
                        )
                }
            } catch (_: IOException) {
                Refinement.Rejected(LaunchReadFailure.UNAVAILABLE)
            } catch (_: SecurityException) {
                Refinement.Rejected(LaunchReadFailure.UNAVAILABLE)
            }
    }
}

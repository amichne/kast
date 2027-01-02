package io.github.amichne.kast.platform.process

import io.github.amichne.kast.distribution.contract.RuntimeTarget
import io.github.amichne.kast.distribution.managed.ManagedHeadlessLaunch
import io.github.amichne.kast.distribution.managed.ManagedHeadlessLaunchFiles
import io.github.amichne.kast.distribution.managed.ManagedLinuxSupport
import io.github.amichne.kast.distribution.managed.SelectedIdeLayout
import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.platform.filesystem.FontConfiguration
import java.io.File
import java.io.IOException
import java.util.concurrent.CompletionStage

/** Observation of a child started by this client. No raw process or signalling capability escapes. */
interface HostChild {
    val isAlive: Boolean

    fun matches(pid: Long, startedAtMillis: Long): Boolean

    fun exitStatus(): CompletionStage<Int>
}

private class StartedHost(private val child: Process) : HostChild {
    override val isAlive: Boolean
        get() = child.isAlive

    override fun matches(pid: Long, startedAtMillis: Long): Boolean =
        child.pid() == pid && child.toHandle().info().startInstant().orElse(null)?.toEpochMilli() == startedAtMillis

    override fun exitStatus(): CompletionStage<Int> = child.onExit().thenApply { it.exitValue() }
}

enum class HostStartFailure {
    UNSUPPORTED_TARGET,
    WRONG_LAYOUT,
    FILES_UNAVAILABLE,
    START_FAILED,
}

/** Created at composition, once per process. Both paths support only a managed, privately prepared Host. */
class HostProcessPlatform private constructor(private val target: RuntimeTarget, val executablePath: String) {
    fun start(specification: ManagedHeadlessLaunch): Refinement<HostChild, HostStartFailure> =
        try {
            when (val result = prepare(specification)) {
                is Refinement.Rejected -> result
                is Refinement.Refined -> result.value.start()
            }
        } catch (_: IOException) {
            Refinement.Rejected(HostStartFailure.START_FAILED)
        } catch (_: SecurityException) {
            Refinement.Rejected(HostStartFailure.START_FAILED)
        }

    internal fun prepare(specification: ManagedHeadlessLaunch): Refinement<HostProcessInput, HostStartFailure> {
        val layout =
            when (target) {
                RuntimeTarget.MACOS_ARM64,
                RuntimeTarget.MACOS_X64 -> SelectedIdeLayout.MACOS_BUNDLE
                RuntimeTarget.LINUX_ARM64,
                RuntimeTarget.LINUX_X64 -> SelectedIdeLayout.LINUX_DIRECTORY
            }
        val installation = specification.installation
        if (installation.launch.layout != layout) return Refinement.Rejected(HostStartFailure.WRONG_LAYOUT)
        return Refinement.Refined(HostProcessInput(specification, ManagedLinuxSupport.select(installation)))
    }

    companion object {
        fun current(): Refinement<HostProcessPlatform, HostStartFailure> =
            when (
                val target =
                    RuntimeTarget.select(
                        System.getProperty("os.name").orEmpty(),
                        System.getProperty("os.arch").orEmpty(),
                    )
            ) {
                is Refinement.Rejected -> Refinement.Rejected(HostStartFailure.UNSUPPORTED_TARGET)
                is Refinement.Refined ->
                    Refinement.Refined(forTarget(target.value, System.getenv("PATH") ?: "/usr/bin:/bin"))
            }

        internal fun forTarget(target: RuntimeTarget, path: String = "/usr/bin:/bin") =
            HostProcessPlatform(target, path)
    }
}

internal class HostProcessInput(
    private val specification: ManagedHeadlessLaunch,
    private val support: ManagedLinuxSupport,
) {
    val environment: Map<String, String>
        get() =
            specification.environment +
                when (support) {
                    ManagedLinuxSupport.Absent -> emptyMap()
                    is ManagedLinuxSupport.Bundled ->
                        mapOf(
                            "LD_LIBRARY_PATH" to support.libraries.toString(),
                            "FONTCONFIG_FILE" to support.fontConfiguration.toString(),
                            "XDG_CACHE_HOME" to specification.installation.userHome.resolve(".cache").toString(),
                        )
                }

    fun publish() =
        ManagedHeadlessLaunchFiles.write(
            specification,
            when (support) {
                ManagedLinuxSupport.Absent -> FontConfiguration.Absent
                is ManagedLinuxSupport.Bundled -> FontConfiguration.Bundled(support.fontConfigurationContent)
            },
        )

    fun start(): Refinement<HostChild, HostStartFailure> {
        when (publish()) {
            is Refinement.Rejected -> return Refinement.Rejected(HostStartFailure.FILES_UNAVAILABLE)
            is Refinement.Refined -> Unit
        }
        val marker = observeHostMarker(specification.installation.config)
        when (ManagedHeadlessLaunchFiles.settle(specification, marker)) {
            is Refinement.Rejected -> return Refinement.Rejected(HostStartFailure.FILES_UNAVAILABLE)
            is Refinement.Refined -> Unit
        }
        val process =
            ProcessBuilder(specification.arguments)
                .directory(specification.installation.state.toFile())
                .redirectInput(ProcessBuilder.Redirect.from(File("/dev/null")))
                .apply {
                    environment().clear()
                    environment().putAll(this@HostProcessInput.environment)
                    redirectOutput(ProcessBuilder.Redirect.appendTo(specification.launcherLog.toFile()))
                    redirectErrorStream(true)
                }
                .start()
        return Refinement.Refined(StartedHost(process))
    }
}

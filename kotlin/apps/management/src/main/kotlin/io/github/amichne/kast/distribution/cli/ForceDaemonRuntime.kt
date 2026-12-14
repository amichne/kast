package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.ManagementRoot
import io.github.amichne.kast.distribution.contract.NativeControlEntry
import io.github.amichne.kast.distribution.contract.admitNativeControlProcessInvocation
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import java.security.MessageDigest
import java.time.Duration
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@JvmInline
internal value class ResetServiceLabel private constructor(val value: String) {
    companion object {
        fun selected(installation: Path): ResetServiceLabel {
            val hash =
                MessageDigest.getInstance("SHA-256")
                    .digest(installation.toString().toByteArray())
                    .joinToString("") { "%02x".format(it) }
                    .take(32)
            return ResetServiceLabel("io.github.amichne.kast.broker.$hash")
        }
    }
}

@Serializable
internal enum class ResetLaunchVariant(val suffix: String) {
    LEGACY_LOGIN(".login"),
    CURRENT(""),
}

internal sealed interface ResetLaunchCommand {
    val label: ResetServiceLabel

    data class Inspect(
        override val label: ResetServiceLabel,
        val variant: ResetLaunchVariant,
        val allowance: Duration = Duration.ofSeconds(DEFAULT_RESET_LAUNCH_SECONDS),
    ) : ResetLaunchCommand

    data class Bootout(override val label: ResetServiceLabel, val variant: ResetLaunchVariant) : ResetLaunchCommand
}

@Serializable
internal sealed interface ResetCommandObservation {
    @Serializable @SerialName("EXITED") data class Exited(val code: Int) : ResetCommandObservation

    @Serializable @SerialName("UNAVAILABLE") data object Unavailable : ResetCommandObservation

    @Serializable @SerialName("DEADLINE_EXCEEDED") data object DeadlineExceeded : ResetCommandObservation

    @Serializable @SerialName("INTERRUPTED") data object Interrupted : ResetCommandObservation
}

internal sealed interface ResetProcessTable {
    data class Observed(val processes: List<LifecycleProcessSnapshot>) : ResetProcessTable

    data object Unavailable : ResetProcessTable
}

internal interface ForceDaemonRuntime {
    fun launch(command: ResetLaunchCommand, home: Path): ResetCommandObservation

    fun processes(): ResetProcessTable

    fun capture(process: ResetScopedProcess): ResetSharedSocketCapture

    fun retire(process: ResetSharedSocketCapture.Captured, allowance: Duration): LifecycleProcessObservation
}

internal class ResetScopedProcess private constructor(val snapshot: LifecycleProcessSnapshot, val root: Path) {
    companion object {
        private val mains =
            setOf(
                "io.github.amichne.kast.cli.KastDaemonMain",
                "io.github.amichne.kast.cli.KastServiceMain",
                "io.github.amichne.kast.appserver.KastCodexMain",
                "io.github.amichne.kast.appserver.KastCodexMainKt",
                "io.github.amichne.kast.cli.publicshell.KastPublicCliMain",
                "io.github.amichne.kast.cli.mcp.KastMcpMain",
            )

        fun select(snapshot: LifecycleProcessSnapshot, root: Path): ResetProcessSelection {
            val command =
                try {
                    Path.of(snapshot.command)
                } catch (_: IllegalArgumentException) {
                    return ResetProcessSelection.Unrelated
                }
            if (isNativeControlProcessExecutable(command) && command.startsWith(root))
                return nativeSelected(snapshot, root)
            controlEntry(command, snapshot.arguments, root)?.let {
                return entrySelected(it, snapshot, root)
            }
            val direct = directSelected(command, root) || shellSelected(command, snapshot.arguments, root)
            val java = jvmSelected(command, snapshot.arguments, root)
            val codex = ResetCodexListener.selects(command, snapshot.arguments, root)
            return when {
                !direct && !java && !codex -> ResetProcessSelection.Unrelated
                else -> admitSnapshot(snapshot, root)
            }
        }

        private fun jvmSelected(command: Path, arguments: List<String>, root: Path): Boolean =
            mainIndex(command, arguments, root)?.let { arguments[it] in mains } ?: false

        /** The entry arguments of a JVM running the single Control entry from this installation's class path. */
        private fun controlEntry(command: Path, arguments: List<String>, root: Path): List<String>? =
            mainIndex(command, arguments, root)
                ?.takeIf { arguments[it] == "io.github.amichne.kast.cli.KastControlMain" }
                ?.let { arguments.drop(it + 1) }

        /** The main class position of a `java` process whose class path lies beneath [root]. */
        private fun mainIndex(command: Path, arguments: List<String>, root: Path): Int? {
            val classpath = arguments.indexOfFirst { it == "-cp" || it == "-classpath" }
            val main = classpath + 2
            val selected =
                command.fileName.toString() == "java" &&
                    classpath >= 0 &&
                    main < arguments.size &&
                    classpathSelected(arguments[classpath + 1], root)
            return main.takeIf { selected }
        }

        private fun nativeSelected(snapshot: LifecycleProcessSnapshot, root: Path): ResetProcessSelection =
            entrySelected(snapshot.arguments, snapshot, root)

        private fun entrySelected(
            arguments: List<String>,
            snapshot: LifecycleProcessSnapshot,
            root: Path,
        ): ResetProcessSelection =
            when (val admitted = admitNativeControlProcessInvocation(arguments)) {
                is Refinement.Rejected -> ResetProcessSelection.Rejected
                is Refinement.Refined ->
                    when (admitted.value.entry) {
                        NativeControlEntry.QUERY,
                        NativeControlEntry.MCP,
                        NativeControlEntry.JQ,
                        NativeControlEntry.SERVICE,
                        NativeControlEntry.DAEMON,
                        NativeControlEntry.CODEX -> admitSnapshot(snapshot, root)
                        NativeControlEntry.MANAGEMENT,
                        NativeControlEntry.ARCHIVE_TRAINING,
                        NativeControlEntry.INSTALLER -> ResetProcessSelection.Unrelated
                    }
            }

        private fun admitSnapshot(snapshot: LifecycleProcessSnapshot, root: Path): ResetProcessSelection =
            if (snapshot.pid <= 0 || snapshot.startEpochMillis <= 0) ResetProcessSelection.Rejected
            else ResetProcessSelection.Selected(ResetScopedProcess(snapshot, root))

        private fun directSelected(command: Path, root: Path): Boolean {
            if (!command.isAbsolute || command.normalize() != command) return false
            return command.startsWith(root) &&
                command.fileName.toString() in
                    setOf(
                        "kast-daemon",
                        "kast-service",
                        "kast-mcp",
                        "kast-query",
                        "kast-query-complete",
                        "kast-codex",
                        "kast-mcp-complete",
                        "kast-codex-complete",
                    )
        }

        private fun shellSelected(command: Path, arguments: List<String>, root: Path): Boolean {
            if (command.fileName.toString() !in setOf("sh", "bash", "zsh") || arguments.isEmpty()) return false
            val script =
                try {
                    Path.of(arguments.first())
                } catch (_: IllegalArgumentException) {
                    return false
                }
            return directSelected(script, root)
        }

        private fun classpathSelected(raw: String, root: Path): Boolean =
            raw.split(':').all { entry ->
                try {
                    val path = Path.of(entry)
                    path.isAbsolute && path.normalize() == path && path.startsWith(root)
                } catch (_: IllegalArgumentException) {
                    false
                }
            }
    }
}

internal fun isNativeControlProcessExecutable(command: Path): Boolean =
    command.isAbsolute &&
        command.normalize() == command &&
        command.endsWith(InstallationLayout.Relative.MANAGEMENT_EXECUTABLE.asPath())

internal sealed interface ResetProcessSelection {
    data class Selected(val process: ResetScopedProcess) : ResetProcessSelection

    data object Unrelated : ResetProcessSelection

    data object Rejected : ResetProcessSelection
}

internal sealed interface ResetEffect {
    data object Completed : ResetEffect

    data class Rejected(val failure: ForceResetFailure) : ResetEffect
}

internal class ForceDaemonRetirement(
    private val runtime: ForceDaemonRuntime,
    private val timing: ResetRetirementTiming = ResetRetirementTiming(),
    private val observeWait: (ResetLaunchObservation) -> Unit = { System.err.println(it.asJson()) },
) {
    fun retire(root: Path, home: Path, retained: RetainedResetStorage = RetainedResetStorage.Missing): ResetEffect {
        val scope =
            when (retained) {
                RetainedResetStorage.Missing -> listOf(root)
                is RetainedResetStorage.Held -> listOf(root, retained.directory.resolve("payload"))
            }
        val captured =
            when (val preparation = captureProcesses(scope)) {
                is ResetRetirementPreparation.Prepared -> preparation.processes
                is ResetRetirementPreparation.Rejected -> return preparation.effect
            }
        val label = ResetServiceLabel.selected(ManagementRoot.of(root).management.installation)
        for (variant in ResetLaunchVariant.entries) {
            when (val job = retireJob(label, variant, home)) {
                ResetEffect.Completed -> Unit
                is ResetEffect.Rejected -> return job
            }
        }
        val removed = ResetLoginEntries.remove(home, label)
        if (removed is ResetEffect.Rejected) return removed
        return retireProcesses(scope, captured)
    }

    private fun retireJob(label: ResetServiceLabel, variant: ResetLaunchVariant, home: Path): ResetEffect {
        val before = runtime.launch(ResetLaunchCommand.Inspect(label, variant), home)
        if (before !is ResetCommandObservation.Exited) return rejected(ForceResetFailure.LAUNCH_JOB_REJECTED)
        if (before.code == SERVICE_ABSENT) return ResetEffect.Completed
        if (before.code != 0) return rejected(ForceResetFailure.LAUNCH_JOB_REJECTED)
        val bootout = runtime.launch(ResetLaunchCommand.Bootout(label, variant), home)
        return awaitJobAbsence(label, variant, home, bootout)
    }

    private fun awaitJobAbsence(
        label: ResetServiceLabel,
        variant: ResetLaunchVariant,
        home: Path,
        bootout: ResetCommandObservation,
    ): ResetEffect {
        val deadline = timing.clock() + Duration.ofSeconds(RETIREMENT_SECONDS).toNanos()
        repeat(MAXIMUM_JOB_OBSERVATIONS) {
            val remaining = deadline - timing.clock()
            if (remaining <= 0) return rejectWait(variant, ResetCommandObservation.DeadlineExceeded)
            val after = runtime.launch(ResetLaunchCommand.Inspect(label, variant, Duration.ofNanos(remaining)), home)
            if (after !is ResetCommandObservation.Exited) return rejected(ForceResetFailure.LAUNCH_JOB_REJECTED)
            if (after.code == SERVICE_ABSENT) return ResetEffect.Completed
            if (after.code != 0 || bootout != ResetCommandObservation.Exited(0))
                return rejected(ForceResetFailure.LAUNCH_JOB_REJECTED)
            val pause = minOf(Duration.ofMillis(100).toNanos(), deadline - timing.clock())
            if (pause > 0 && timing.pause(Duration.ofNanos(pause)) == ResetRetirementPause.INTERRUPTED)
                return rejectWait(variant, ResetCommandObservation.Interrupted)
        }
        return rejectWait(variant, ResetCommandObservation.DeadlineExceeded)
    }

    private fun rejectWait(variant: ResetLaunchVariant, outcome: ResetCommandObservation): ResetEffect {
        observeWait(ResetLaunchObservation(ResetLaunchStage.WAIT, variant, outcome))
        return rejected(ForceResetFailure.LAUNCH_JOB_REJECTED)
    }

    private fun captureProcesses(scope: List<Path>): ResetRetirementPreparation {
        val table = runtime.processes()
        if (table !is ResetProcessTable.Observed || table.processes.size > MAXIMUM_PROCESSES)
            return ResetRetirementPreparation.Rejected(rejected(ForceResetFailure.PROCESS_OBSERVATION_REJECTED))
        val processes = mutableListOf<ResetSharedSocketCapture.Captured>()
        for (snapshot in table.processes) {
            when (val selected = select(snapshot, scope)) {
                ResetProcessSelection.Unrelated -> Unit
                ResetProcessSelection.Rejected ->
                    return ResetRetirementPreparation.Rejected(rejected(ForceResetFailure.PROCESS_OBSERVATION_REJECTED))
                is ResetProcessSelection.Selected -> {
                    when (val captured = runtime.capture(selected.process)) {
                        is ResetSharedSocketCapture.Captured -> processes += captured
                        ResetSharedSocketCapture.Retired -> Unit
                        ResetSharedSocketCapture.Rejected ->
                            return ResetRetirementPreparation.Rejected(
                                rejected(ForceResetFailure.PROCESS_RETIREMENT_REJECTED)
                            )
                    }
                }
            }
        }
        return ResetRetirementPreparation.Prepared(processes)
    }

    private fun retireProcesses(scope: List<Path>, captured: List<ResetSharedSocketCapture.Captured>): ResetEffect {
        val deadline = System.nanoTime() + Duration.ofSeconds(RETIREMENT_SECONDS).toNanos()
        for (process in captured) {
            val result = retireSelected(process, deadline)
            if (result is ResetEffect.Rejected) return result
        }
        val final = runtime.processes()
        return if (
            final is ResetProcessTable.Observed &&
                final.processes.size <= MAXIMUM_PROCESSES &&
                final.processes.all {
                    select(it, scope) == ResetProcessSelection.Unrelated
                }
        )
            ResetEffect.Completed
        else rejected(ForceResetFailure.PROCESS_RETIREMENT_REJECTED)
    }

    private fun select(snapshot: LifecycleProcessSnapshot, scope: List<Path>): ResetProcessSelection {
        for (root in scope) {
            when (val selected = ResetScopedProcess.select(snapshot, root)) {
                is ResetProcessSelection.Selected -> return selected
                ResetProcessSelection.Rejected -> return selected
                ResetProcessSelection.Unrelated -> Unit
            }
        }
        return ResetProcessSelection.Unrelated
    }

    private fun retireSelected(process: ResetSharedSocketCapture.Captured, deadline: Long): ResetEffect {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) return rejected(ForceResetFailure.PROCESS_RETIREMENT_REJECTED)
        val observed = runtime.retire(process, Duration.ofNanos(remaining))
        return if (incarnationRetired(process.process.snapshot, observed)) ResetEffect.Completed
        else rejected(ForceResetFailure.PROCESS_RETIREMENT_REJECTED)
    }

    private fun incarnationRetired(prior: LifecycleProcessSnapshot, observed: LifecycleProcessObservation): Boolean =
        when (observed) {
            LifecycleProcessObservation.Absent -> true
            LifecycleProcessObservation.Unavailable,
            is LifecycleProcessObservation.IdentityOnly -> false
            is LifecycleProcessObservation.Present ->
                observed.snapshot.pid == prior.pid && observed.snapshot.startEpochMillis != prior.startEpochMillis
        }

    private fun rejected(failure: ForceResetFailure): ResetEffect.Rejected = ResetEffect.Rejected(failure)

    companion object {
        private const val MAXIMUM_PROCESSES = 16384
        private const val MAXIMUM_JOB_OBSERVATIONS = 300
        private const val SERVICE_ABSENT = 113
        private const val RETIREMENT_SECONDS = 30L
    }
}

private sealed interface ResetRetirementPreparation {
    data class Prepared(val processes: List<ResetSharedSocketCapture.Captured>) : ResetRetirementPreparation

    data class Rejected(val effect: ResetEffect.Rejected) : ResetRetirementPreparation
}

private const val DEFAULT_RESET_LAUNCH_SECONDS = 10L

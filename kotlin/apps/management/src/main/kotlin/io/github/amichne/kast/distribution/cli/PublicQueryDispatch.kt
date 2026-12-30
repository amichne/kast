package io.github.amichne.kast.distribution.cli

import com.github.ajalt.clikt.core.Context
import io.github.amichne.kast.distribution.contract.InstallationLayout
import io.github.amichne.kast.distribution.contract.InstallationManifest
import io.github.amichne.kast.kernel.Refinement
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Required
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import sun.misc.Signal

/**
 * The first word of each public command, with its line in the root help. The installed executable sends exactly these
 * words to the public command line, and each public command takes its first word from here.
 */
enum class PublicCommandWord(val word: String, val summary: String) {
    QUERY("query", "Select declarations, traverse relations, trace affected uses, or investigate value flow."),
    RESULT("result", "Read or resume a retained query result."),
    SOURCE("source", "Read source from an issued reference."),
    DIAGNOSTIC("diagnostic", "Read compiler diagnostics for a selected path."),
    DECLARED_EFFECTS(
        "declared-effects",
        "List each declared effect set and what a --declared-effects query does with each rule.",
    ),
    INSPECTION("inspection", "Run the inspections of an IntelliJ profile on Kotlin files, and write nothing."),
    RULE("rule", "Decide one committed rule on the current source, or print its baseline."),
    EDIT("edit", "Edit a declaration or clean up files with a profile, and print the change receipt."),
    DESCRIBE("describe", "Discover installed commands, schemas, and examples."),
}

fun isPublicQueryNamespace(name: String?): Boolean = PublicCommandWord.entries.any { it.word == name }

/** The namespaces the persistent coordinator serves for the Control executable, in a stable order. */
fun publicQueryNamespaceNames(): List<String> = PublicCommandWord.entries.map { it.word }.sorted()

internal class PublicQueryNamespace(private val namespace: PublicCommandWord) : ManagementNode(namespace.word) {
    override fun help(context: Context) = namespace.summary

    override fun selection(): ManagementCommand? = null
}

/** The native adapter admits installation ownership, never semantic syntax. */
internal fun runInstalledPublicQuery(
    arguments: List<String>,
    directory: Path,
    environment: Map<String, String>,
): Int {
    val started = System.nanoTime()
    val exit = dispatchInstalledPublicQuery(arguments, directory, environment)
    ControlStageTrace.record(
        ControlStage.END_TO_END,
        if (exit == 0) ControlStageOutcome.COMPLETED else ControlStageOutcome.REJECTED,
        started,
    )
    return exit
}

private fun dispatchInstalledPublicQuery(
    arguments: List<String>,
    directory: Path,
    environment: Map<String, String>,
): Int =
    when (val launcher = selectPublicQueryLauncher(environment)) {
        is PublicQueryLauncher.Admitted ->
            try {
                ControlStageTrace.observe(
                    ControlStage.QUERY_CHILD_LAUNCH,
                    { if (it == 0) ControlStageOutcome.COMPLETED else ControlStageOutcome.REJECTED },
                ) {
                    runOwnedPublicQueryChild(listOf(launcher.path.toString()) + arguments, directory, environment)
                }
            } catch (_: IOException) {
                publishPublicQueryStartupFailure(PublicQueryStartupFailure.CATALOG_UNAVAILABLE)
            } catch (_: RuntimeException) {
                publishPublicQueryStartupFailure(PublicQueryStartupFailure.INVOCATION_FAILED)
            }
        PublicQueryLauncher.Unavailable ->
            publishPublicQueryStartupFailure(PublicQueryStartupFailure.CATALOG_UNAVAILABLE)
    }

internal sealed interface PublicQueryLauncher {
    class Admitted private constructor(val path: Path) : PublicQueryLauncher {
        companion object {
            fun fromInstallation(installation: Path, manifest: InstallationManifest): PublicQueryLauncher {
                val relative = InstallationLayout.Relative.QUERY_COMPLETE_EXECUTABLE
                val path = relative.under(installation)
                val executablePayloads =
                    listOf(
                        InstallationLayout.Relative.QUERY_EXECUTABLE,
                        relative,
                        InstallationLayout.Relative.MANAGEMENT_EXECUTABLE,
                    )
                return if (
                    executablePayloads.all {
                        payloadOwned(installation, manifest, it.value) && Files.isExecutable(it.under(installation))
                    }
                )
                    Admitted(path)
                else Unavailable
            }
        }
    }

    data object Unavailable : PublicQueryLauncher
}

internal fun selectPublicQueryLauncher(environment: Map<String, String>): PublicQueryLauncher =
    try {
        when (val root = resolveManagementRoot(environment)) {
            is ManagementRootResolution.Rejected -> PublicQueryLauncher.Unavailable
            is ManagementRootResolution.Selected -> {
                val installation = selectedInstallation(root.root).version.path
                when (val manifest = readBundledManifest(installation)) {
                    is BundledManifestRead.Read ->
                        PublicQueryLauncher.Admitted.fromInstallation(installation, manifest.manifest)
                    BundledManifestRead.Invalid,
                    BundledManifestRead.Unavailable -> PublicQueryLauncher.Unavailable
                }
            }
        }
    } catch (_: ManagementRejected) {
        PublicQueryLauncher.Unavailable
    } catch (_: IOException) {
        PublicQueryLauncher.Unavailable
    } catch (_: SecurityException) {
        PublicQueryLauncher.Unavailable
    }

/** Selects the same physical installation as the public query launcher without hashing the payload. */
fun selectedPublicQueryInstallation(environment: Map<String, String>): Path? =
    try {
        when (val selected = resolveManagementRoot(environment)) {
            is ManagementRootResolution.Rejected -> null
            is ManagementRootResolution.Selected -> selectedInstallation(selected.root).version.path
        }
    } catch (_: ManagementRejected) {
        null
    } catch (_: IOException) {
        null
    } catch (_: SecurityException) {
        null
    }

@Serializable
private data class PublicQueryStartupRejection(
    val failure: PublicQueryStartupFailure,
    @Required val type: String = "rejected",
)

@Serializable
@Suppress("MagicNumber") // These literals define the public process contract.
private enum class PublicQueryStartupFailure(val exit: Int) {
    CATALOG_UNAVAILABLE(4),
    INVOCATION_FAILED(1),
}

private fun publishPublicQueryStartupFailure(failure: PublicQueryStartupFailure): Int {
    println(managementJson.encodeToString(PublicQueryStartupRejection(failure)))
    System.out.flush()
    return if (System.out.checkError()) PUBLIC_OUTPUT_IO_EXIT else failure.exit
}

private const val PUBLIC_OUTPUT_IO_EXIT = 5

@Suppress("MagicNumber") // POSIX signal exit values are fixed external codes.
internal enum class PublicQuerySignal(val signalName: String, val exit: Int) {
    INTERRUPT("INT", 130),
    TERMINATE("TERM", 143),
}

/** The child owns response publication. The parent forwards its status after reaping it. */
internal fun runOwnedPublicQueryChild(
    command: List<String>,
    directory: Path,
    environment: Map<String, String>,
    output: OwnedChildOutput = OwnedChildOutput.Inherited,
): Int = OwnedChildSession().run(command, directory, environment, output)

/** One process-entry signal owner spans setup children, gaps, and the final task. */
internal class OwnedChildSession {
    private val owner = PublicQueryChildOwner()

    init {
        Signal.handle(Signal("INT")) { cancel(PublicQuerySignal.INTERRUPT) }
        Signal.handle(Signal("TERM")) { cancel(PublicQuerySignal.TERMINATE) }
    }

    fun cancel(signal: PublicQuerySignal) = owner.cancel(signal)

    fun admitContinuation(): Refinement<Unit, PublicQuerySignal> = owner.admitContinuation()

    fun run(
        command: List<String>,
        directory: Path,
        environment: Map<String, String>,
        output: OwnedChildOutput = OwnedChildOutput.Inherited,
        onCancel: (PublicQuerySignal, Process) -> Unit = { _, _ -> },
    ): Int =
        owner.run(output, onCancel) {
            ProcessBuilder(command)
                .directory(directory.toFile())
                .apply {
                    environment().clear()
                    environment().putAll(environment)
                }
                .inheritIO()
                .apply {
                    if (output != OwnedChildOutput.Inherited) redirectOutput(ProcessBuilder.Redirect.PIPE)
                    if (output is OwnedChildOutput.Diagnostics) {
                        redirectInput(ProcessBuilder.Redirect.PIPE)
                        redirectErrorStream(true)
                    }
                    if (output is OwnedChildOutput.Capture) {
                        redirectInput(ProcessBuilder.Redirect.PIPE)
                        redirectError(ProcessBuilder.Redirect.DISCARD)
                    }
                }
                .start()
        }
}

private sealed interface PublicQueryChildState {
    data object Pending : PublicQueryChildState

    data class Cancelled(val signal: PublicQuerySignal) : PublicQueryChildState

    data class Running(val child: Process, val onCancel: (PublicQuerySignal, Process) -> Unit) : PublicQueryChildState

    data object Reaped : PublicQueryChildState
}

private class PublicQueryChildOwner {
    private var state: PublicQueryChildState = PublicQueryChildState.Pending

    @Synchronized
    fun admitContinuation(): Refinement<Unit, PublicQuerySignal> =
        when (val current = state) {
            is PublicQueryChildState.Cancelled -> Refinement.Rejected(current.signal)
            PublicQueryChildState.Pending,
            PublicQueryChildState.Reaped,
            is PublicQueryChildState.Running -> Refinement.Refined(Unit)
        }

    fun run(
        output: OwnedChildOutput,
        onCancel: (PublicQuerySignal, Process) -> Unit,
        start: () -> Process,
    ): Int {
        val started =
            synchronized(this) {
                when (val current = state) {
                    PublicQueryChildState.Pending,
                    PublicQueryChildState.Reaped -> PublicQueryChildState.Running(start(), onCancel).also { state = it }
                    is PublicQueryChildState.Cancelled -> current
                    is PublicQueryChildState.Running -> error("Owned child already running")
                }
            }
        return when (started) {
            is PublicQueryChildState.Cancelled -> started.signal.exit
            is PublicQueryChildState.Running -> reap(started.child, output)
            PublicQueryChildState.Pending,
            PublicQueryChildState.Reaped -> error("Public query child did not start")
        }
    }

    @Synchronized
    fun cancel(signal: PublicQuerySignal) {
        when (val current = state) {
            PublicQueryChildState.Pending,
            PublicQueryChildState.Reaped -> state = PublicQueryChildState.Cancelled(signal)
            is PublicQueryChildState.Running -> {
                state = PublicQueryChildState.Cancelled(signal)
                try {
                    if (current.child.isAlive) current.onCancel(signal, current.child)
                } finally {
                    forwardPublicQuerySignal(current.child, signal)
                }
            }
            is PublicQueryChildState.Cancelled -> Unit
        }
    }

    private fun reap(child: Process, output: OwnedChildOutput): Int =
        try {
            val delivery = deliverOwnedChildOutput(child, output)
            if (delivery is ChildOutputDelivery.Rejected && child.isAlive) child.destroyForcibly()
            val status = child.waitFor()
            completedExit(status, delivery)
        } catch (_: InterruptedException) {
            cancel(PublicQuerySignal.TERMINATE)
            child.destroy()
            waitForOwnedChild(child)
            Thread.currentThread().interrupt()
            PublicQuerySignal.TERMINATE.exit
        } finally {
            if (child.isAlive) {
                child.destroyForcibly()
                waitForOwnedChild(child)
            }
            synchronized(this) {
                if (state !is PublicQueryChildState.Cancelled) state = PublicQueryChildState.Reaped
            }
        }

    private fun completedExit(status: Int, delivery: ChildOutputDelivery): Int =
        synchronized(this) {
            when (val current = state) {
                is PublicQueryChildState.Cancelled -> current.signal.exit
                is PublicQueryChildState.Running ->
                    when (delivery) {
                        ChildOutputDelivery.Delivered -> status
                        is ChildOutputDelivery.Rejected ->
                            if (status in PublicQuerySignal.entries.map { it.exit }) status else delivery.exit
                    }
                PublicQueryChildState.Pending,
                PublicQueryChildState.Reaped -> error("Owned child lost before reap")
            }
        }
}

private fun waitForOwnedChild(child: Process) {
    var interrupted = false
    while (child.isAlive) {
        try {
            child.waitFor()
        } catch (_: InterruptedException) {
            interrupted = true
        }
    }
    if (interrupted) Thread.currentThread().interrupt()
}

private fun forwardPublicQuerySignal(child: Process, signal: PublicQuerySignal) {
    if (child.isAlive) {
        try {
            val sender =
                ProcessBuilder("/bin/kill", "-s", signal.signalName, child.pid().toString())
                    .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                    .redirectError(ProcessBuilder.Redirect.DISCARD)
                    .start()
            waitForOwnedChild(sender)
            if (sender.exitValue() != 0 && child.isAlive) child.destroy()
        } catch (_: IOException) {
            child.destroy()
        }
    }
}

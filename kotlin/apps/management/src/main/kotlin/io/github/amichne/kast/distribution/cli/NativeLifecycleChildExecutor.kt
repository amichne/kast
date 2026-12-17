package io.github.amichne.kast.distribution.cli

import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.serialization.encodeToString

private const val SERVICE_DEADLINE_SECONDS = 45L
private const val FRESH_INSTALLER_DEADLINE_SECONDS = 300L
private const val SERVICE_TERMINATION_SECONDS = 5L

@kotlinx.serialization.Serializable
internal enum class LifecycleChildPurpose(val deadlineSeconds: Long) {
    SERVICE(SERVICE_DEADLINE_SECONDS),
    INSTALLER(FRESH_INSTALLER_DEADLINE_SECONDS),
}

internal object NativeLifecycleChildExecutor : LifecycleChildExecutor {
    override fun execute(
        command: List<String>,
        directory: Path,
        environment: Map<String, String>,
    ): LifecycleChildObservation = executeBounded(command, directory, environment, LifecycleChildPurpose.SERVICE)

    internal fun executeBounded(
        command: List<String>,
        directory: Path,
        environment: Map<String, String>,
        purpose: LifecycleChildPurpose,
        start: (List<String>, Path, Map<String, String>, LifecycleChildPurpose) -> Process = ::startChild,
        observe: (LifecycleChildExecutionObservation) -> Unit = {
            System.err.println(managementJson.encodeToString<LifecycleChildExecutionObservation>(it))
        },
    ): LifecycleChildObservation {
        // A service child's standard error is drained while it runs; its last line may be its failure document.
        val tail = if (purpose == LifecycleChildPurpose.SERVICE) ErrorTail() else null
        val observed = executeObserved(command, directory, environment, purpose, tail, start, observe)
        val failed = observed is LifecycleChildExecutionObservation.Exited && observed.exitCode != 0
        return observed.asChildObservation(if (failed && tail != null) admitServiceRejection(tail.await()) else null)
    }

    @Suppress("LongParameterList")
    private fun executeObserved(
        command: List<String>,
        directory: Path,
        environment: Map<String, String>,
        purpose: LifecycleChildPurpose,
        tail: ErrorTail?,
        start: (List<String>, Path, Map<String, String>, LifecycleChildPurpose) -> Process,
        observe: (LifecycleChildExecutionObservation) -> Unit,
    ): LifecycleChildExecutionTerminal {
        val action = lifecycleChildAction(command, purpose)
        observe(LifecycleChildExecutionObservation.Started(action, purpose))
        val child =
            try {
                start(command, directory, environment, purpose).also { tail?.drain(it) }
            } catch (_: Exception) {
                return LifecycleChildExecutionObservation.Unavailable(
                        action = action,
                        purpose = purpose,
                        failure = LifecycleChildUnavailability.START_REJECTED,
                    )
                    .also(observe)
            }
        val observed: LifecycleChildExecutionTerminal =
            try {
                if (child.waitFor(purpose.deadlineSeconds, TimeUnit.SECONDS))
                    LifecycleChildExecutionObservation.Exited(
                        action = action,
                        purpose = purpose,
                        exitCode = child.exitValue(),
                    )
                else {
                    terminateChild(child, purpose)
                    child.waitFor(SERVICE_TERMINATION_SECONDS, TimeUnit.SECONDS)
                    LifecycleChildExecutionObservation.DeadlineExceeded(action, purpose)
                }
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                LifecycleChildExecutionObservation.Unavailable(
                    action = action,
                    purpose = purpose,
                    failure = LifecycleChildUnavailability.INTERRUPTED,
                )
            } catch (_: Exception) {
                LifecycleChildExecutionObservation.Unavailable(
                    action = action,
                    purpose = purpose,
                    failure = LifecycleChildUnavailability.OBSERVATION_REJECTED,
                )
            } finally {
                io.github.amichne.kast.distribution.cli.retireAndReapOwnedProcess(child) {
                    terminateChild(child, purpose)
                }
            }
        return observed.also(observe)
    }

    private fun startChild(
        command: List<String>,
        directory: Path,
        environment: Map<String, String>,
        purpose: LifecycleChildPurpose,
    ): Process =
        ProcessBuilder(command)
            .directory(directory.toFile())
            .apply {
                environment().clear()
                environment().putAll(environment)
            }
            // Service diagnostics retain only their last line, which a reader drains while the child runs.
            .redirectOutput(
                if (purpose == LifecycleChildPurpose.INSTALLER)
                    ProcessBuilder.Redirect.appendTo(Path.of("/dev/stderr").toFile())
                else ProcessBuilder.Redirect.DISCARD
            )
            .redirectError(
                if (purpose == LifecycleChildPurpose.INSTALLER) ProcessBuilder.Redirect.INHERIT
                else ProcessBuilder.Redirect.PIPE
            )
            .start()

    private fun terminateChild(child: Process, purpose: LifecycleChildPurpose) {
        if (purpose == LifecycleChildPurpose.INSTALLER) {
            child.descendants().use { descendants ->
                descendants.toList().asReversed().forEach { it.destroyForcibly() }
            }
        }
        child.destroyForcibly()
    }
}

/**
 * Drains a service child's standard error while it runs, so the child never blocks on a full pipe, and keeps its last
 * line. A descendant that holds the pipe after the child is reaped bounds the wait at [SERVICE_TERMINATION_SECONDS].
 */
private class ErrorTail {
    private val last = LastLine()
    private var reader: Thread? = null

    fun drain(child: Process) {
        reader =
            Thread.ofVirtual().start {
                try {
                    child.errorStream.use { stream ->
                        val buffer = ByteArray(BUFFER_BYTES)
                        var read = stream.read(buffer)
                        while (read >= 0) {
                            for (index in 0 until read) last.accept(buffer[index])
                            read = stream.read(buffer)
                        }
                    }
                } catch (_: java.io.IOException) {
                    // A closed pipe ends the tail; what was read remains.
                }
                last.end()
            }
    }

    fun await(): String? {
        val drained = reader ?: return null
        return try {
            if (drained.join(java.time.Duration.ofSeconds(SERVICE_TERMINATION_SECONDS))) last.text else null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            null
        }
    }

    private companion object {
        const val BUFFER_BYTES = 8192
    }
}

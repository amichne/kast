package io.github.amichne.kast.coordinator

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path
import kotlinx.coroutines.runBlocking

/** The installed coordinator process: admits its configuration, starts, and serves until termination. */
class InstalledCoordinatorServerRunner
private constructor(
    private val kastExecutable: Path,
    private val userHome: Path,
    private val environment: Map<String, String>,
    private val semantic: CoordinatorSemantic,
) : CoordinatorServerRunner {
    /**
     * Each request's admitted runtime settings reach [requests], which owns conflicts with its bindings. [invocations]
     * additionally serves thin-frontend public shell invocations over the same executor.
     */
    constructor(
        kastExecutable: Path,
        userHome: Path,
        environment: Map<String, String>,
        requests: CoordinatorRequestExecutor,
        invocations: PublicInvocations? = null,
    ) : this(kastExecutable, userHome, environment, CoordinatorSemantic.RequestBound(requests, invocations))

    override fun serve(): CoordinatorServerRun {
        val options =
            when (val admission = InstalledCoordinatorConfiguration.admit(kastExecutable, userHome, environment)) {
                is Refinement.Refined -> admission.value
                is Refinement.Rejected -> return CoordinatorServerRun.Rejected(admission.failure.serverFailure())
            }
        return try {
            runBlocking {
                val running =
                    when (val started = InstalledCoordinator.start(options, semantic)) {
                        is InstalledCoordinatorStart.Started -> started.coordinator
                        is InstalledCoordinatorStart.Rejected ->
                            return@runBlocking CoordinatorServerRun.Rejected(started.failure)
                    }
                val hook = Thread({ runBlocking { running.close() } }, "kast-coordinator-shutdown")
                Runtime.getRuntime().addShutdownHook(hook)
                try {
                    running.awaitTermination()
                    CoordinatorServerRun.Stopped
                } finally {
                    try {
                        Runtime.getRuntime().removeShutdownHook(hook)
                    } catch (_: IllegalStateException) {
                        /* Registered hook owns JVM shutdown. */
                    }
                    running.close()
                }
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            CoordinatorServerRun.Rejected(CoordinatorServerFailure.INTERRUPTED)
        }
    }
}

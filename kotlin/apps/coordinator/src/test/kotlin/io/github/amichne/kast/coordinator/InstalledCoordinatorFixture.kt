package io.github.amichne.kast.coordinator

/** Starts a coordinator whose one executor serves the launch environment. */
internal suspend fun InstalledCoordinator.Companion.start(
    options: InstalledCoordinatorOptions,
    semantic: CoordinatorOperationExecutor,
): InstalledCoordinatorStart = start(options, CoordinatorSemantic.LaunchBound(semantic))

/** Starts a coordinator whose executor admits each request. */
internal suspend fun InstalledCoordinator.Companion.start(
    options: InstalledCoordinatorOptions,
    requests: CoordinatorRequestExecutor,
    invocations: PublicInvocations? = null,
): InstalledCoordinatorStart = start(options, CoordinatorSemantic.RequestBound(requests, invocations))

/** Publishes no startup activity. */
internal object DisabledStartupActivity : CoordinatorStartupActivitySink {
    override fun publish(activity: CoordinatorStartupActivity): CoordinatorStartupActivityPublication =
        CoordinatorStartupActivityPublication.SKIPPED
}

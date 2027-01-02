package io.github.amichne.kast.distribution.cli

internal data class LifecycleExecution(
    val child: LifecycleChildExecutor = NativeLifecycleChildExecutor,
    val observe: (LifecycleObservation) -> Unit = { System.err.println(managementJson.encodeToString(it)) },
)

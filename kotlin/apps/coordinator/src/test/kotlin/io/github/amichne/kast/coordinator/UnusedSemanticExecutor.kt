package io.github.amichne.kast.coordinator

/** A coordinator under test that must never reach semantic execution. */
internal val unusedSemanticExecutor = CoordinatorOperationExecutor { _, _ ->
    error("semantic execution is outside this test")
}

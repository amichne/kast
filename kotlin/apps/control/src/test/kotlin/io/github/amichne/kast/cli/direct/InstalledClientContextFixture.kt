package io.github.amichne.kast.cli.direct

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

/** Locates and verifies an installed payload in one step. */
internal fun InstalledClientContext.Companion.admit(
    payload: Path,
    environment: Map<String, String>,
): Refinement<InstalledClientContext, ClientInstallationFailure> =
    when (val located = InstalledClientBinding.locate(payload, environment)) {
        is Refinement.Rejected -> located
        is Refinement.Refined -> verify(located.value)
    }

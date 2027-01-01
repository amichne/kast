package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Path

/** Admits and publishes a container without a service installation. */
internal fun ContainerStore.create(
    request: ContainerCommand.Create,
    directory: Path,
    runtime: AdmittedContainerRuntime,
): Refinement<AdmittedContainer, ContainerFailure> =
    when (val admitted = admitCreation(request, directory)) {
        is Refinement.Rejected -> admitted
        is Refinement.Refined -> create(admitted.value, runtime)
    }

internal fun ContainerStore.create(
    creation: AdmittedContainerCreation,
    runtime: AdmittedContainerRuntime,
): Refinement<AdmittedContainer, ContainerFailure> = withStagedCreation(creation, runtime, ::publishCreation)

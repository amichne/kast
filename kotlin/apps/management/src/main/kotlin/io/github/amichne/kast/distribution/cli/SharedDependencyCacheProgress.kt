package io.github.amichne.kast.distribution.cli

import io.github.amichne.kast.distribution.managed.ManagedHeadlessGradleHome
import io.github.amichne.kast.distribution.managed.SharedDependencyCacheOutcome
import io.github.amichne.kast.kernel.Refinement
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString

@Serializable
internal data class SharedDependencyCacheProgress(
    val result: SharedDependencyCacheOutcome,
    val event: String = "kast_dependency_cache",
)

/** A cold workspace without the read-only copy downloads every dependency, so a skipped copy is never silent. */
internal fun prepareSharedDependencyCache(
    home: Path,
    staging: Path,
    localSeed: Path?,
    observe: (SharedDependencyCacheProgress) -> Unit = { System.err.println(containerJson.encodeToString(it)) },
) {
    val outcome =
        io.github.amichne.kast.distribution.managed.prepareSharedDependencyCache(
            home,
            staging,
            localSeed,
            MAXIMUM_PROFILE_FILES,
        ) { failure ->
            recordContainerFilesystemObservation(containerFilesystemObservation(failure))
        }
    if (outcome != SharedDependencyCacheOutcome.AlreadyPublished) observe(SharedDependencyCacheProgress(outcome))
}

internal fun <T> ContainerStore.withGradleHome(
    creation: AdmittedContainerCreation,
    staging: Path,
    localSeed: Path?,
    stage: () -> Refinement<T, ContainerFailure>,
): Refinement<T, ContainerFailure> {
    if (creation.gradleHome != sharedGradleHome) return stage()
    for (path in listOf(root.resolve("shared"), sharedGradleHome)) {
        when (val private = privateContainerDirectory(path)) {
            is Refinement.Rejected -> return private
            is Refinement.Refined -> Unit
        }
    }
    if (Files.exists(sharedGradleHome.resolve(ManagedHeadlessGradleHome.READ_ONLY_DIRECTORY), NOFOLLOW_LINKS))
        return stage()
    return stageWithDependencyCache(
        prepare = { prepareSharedDependencyCache(sharedGradleHome, staging, localSeed) },
        stage = stage,
    )
}

/**
 * Only the cache worker owns dependency-snapshot. The caller owns the profile and index. Close joins the worker even on
 * interruption or a staging failure, before the caller can publish or delete the shared staging directory.
 */
internal fun <T> stageWithDependencyCache(
    prepare: () -> Unit,
    stage: () -> Refinement<T, ContainerFailure>,
): Refinement<T, ContainerFailure> =
    Executors.newVirtualThreadPerTaskExecutor().use { executor ->
        val cache = executor.submit(prepare)
        val staged = stage()
        try {
            cache.get()
            staged
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            Refinement.Rejected(ContainerFailure.CANCELLED_INTERRUPT)
        } catch (failure: ExecutionException) {
            // Preserve the same typed filesystem failures at the enclosing containerFiles boundary.
            throw failure.cause ?: failure
        }
    }

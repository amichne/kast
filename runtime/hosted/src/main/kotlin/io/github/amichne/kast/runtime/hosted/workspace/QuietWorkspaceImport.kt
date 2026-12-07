package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.openapi.externalSystem.importing.ImportSpecBuilder
import com.intellij.openapi.externalSystem.service.execution.ProgressExecutionMode
import com.intellij.openapi.project.Project

/** Gradle arguments of every managed import; a change to them invalidates a saved imported model. */
internal const val MANAGED_GRADLE_IMPORT_ARGUMENTS =
    "-Dorg.gradle.isolated-projects=false -Didea.gradle.download.sources.force=false"

/** One policy for initial linking and subsequent reload; never changes IDE preferences. */
internal fun quietWorkspaceImport(
    project: Project,
    completion: java.util.concurrent.CompletableFuture<Void>,
    managedHeadless: Boolean = false,
): ImportSpecBuilder =
    ImportSpecBuilder(project, IntellijWorkspaceRefreshPort.GRADLE)
        .use(ProgressExecutionMode.IN_BACKGROUND_ASYNC)
        .withImportProjectData(true)
        .withActivateToolWindowOnStart(false)
        .withActivateToolWindowOnFailure(false)
        .dontNavigateToError()
        .withCallback(completion)
        .apply {
            // JetGradlePlugin mutates excluded tasks after settings evaluation during IDE import.
            // Scope compatibility to the managed import; saved Gradle settings stay authoritative elsewhere.
            if (managedHeadless) withArguments(MANAGED_GRADLE_IMPORT_ARGUMENTS)
        }

package io.github.amichne.kast.runtime.hosted.lifecycle

import com.intellij.openapi.project.Project
import io.github.amichne.kast.protocol.contract.IdeProjectOwnership
import io.github.amichne.kast.workspace.contract.CanonicalWorkspaceRoot
import org.jetbrains.plugins.gradle.settings.GradleSettings

/** The Gradle link an open project holds, relative to its workspace root. */
internal enum class GradleLinkObservation {
    UNLINKED,
    ROOT,
    OTHER_ROOT,
}

/** Reads the project's Gradle link settings; call it on EDT. */
internal fun gradleLinkObservation(project: Project, root: CanonicalWorkspaceRoot): GradleLinkObservation {
    val settings = GradleSettings.getInstance(project).linkedProjectsSettings
    return when {
        settings.isEmpty() -> GradleLinkObservation.UNLINKED
        settings.any { it.externalProjectPath == root.value } -> GradleLinkObservation.ROOT
        else -> GradleLinkObservation.OTHER_ROOT
    }
}

/** How a request prepares a project that is already open. */
internal enum class ExistingProjectPreparation {
    INITIAL_LINK,
    AWAIT_READY,
}

/**
 * Kast links only a project it opened. A managed project without a Gradle link had its first link rejected, for example
 * before the workspace had a Gradle wrapper, so a later request retries that link instead of waiting for a readiness
 * that no model refresh can reach. A borrowed or presented project, and any linked project, keep their readiness wait.
 */
internal fun existingProjectPreparation(
    ownership: IdeProjectOwnership,
    link: GradleLinkObservation,
): ExistingProjectPreparation =
    when (ownership) {
        IdeProjectOwnership.MANAGED ->
            when (link) {
                GradleLinkObservation.UNLINKED -> ExistingProjectPreparation.INITIAL_LINK
                GradleLinkObservation.ROOT,
                GradleLinkObservation.OTHER_ROOT -> ExistingProjectPreparation.AWAIT_READY
            }
        IdeProjectOwnership.BORROWED,
        IdeProjectOwnership.PRESENTED -> ExistingProjectPreparation.AWAIT_READY
    }

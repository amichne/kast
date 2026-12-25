package io.github.amichne.kast.runtime.hosted.workspace.android

import io.github.amichne.kast.workspace.gradle.android.AndroidCompilationName
import io.github.amichne.kast.workspace.gradle.android.GradleIdentityPath
import org.jetbrains.kotlin.idea.gradleTooling.KotlinMPPGradleModel
import org.jetbrains.kotlin.idea.projectModel.KotlinCompilation
import org.jetbrains.kotlin.idea.projectModel.KotlinPlatform
import org.jetbrains.kotlin.idea.projectModel.KotlinTarget

/** What an Android component must know about each project of the import to depend on it. */
internal class ImportedProjects(private val projects: Map<GradleIdentityPath, ImportedProject>) {
    /** IDEA puts this name, not a path, in the id of a module of the root project. */
    fun name(project: GradleIdentityPath): String = projects[project]?.name ?: project.value.substringAfterLast(':')

    /** The source sets that a project without the Android plugin publishes under the name [sourceSet]. */
    fun published(project: GradleIdentityPath, sourceSet: String): List<String> =
        projects[project]?.multiplatform?.published.orEmpty().ifEmpty { listOf(sourceSet) }

    /** The multiplatform source sets that an Android component compiles together with its own source. */
    fun shared(project: GradleIdentityPath, compilation: AndroidCompilationName): List<String> =
        projects[project]?.multiplatform?.shared?.get(compilation).orEmpty()
}

internal class ImportedProject(val name: String, val multiplatform: MultiplatformSourceSets)

/**
 * IDEA makes one module for each source set of a multiplatform project, so a dependency on the project is a dependency
 * on several modules. A project without the multiplatform plugin has [NONE].
 */
internal class MultiplatformSourceSets(
    /** The source sets of the main compilation that an Android project resolves the dependency to. */
    val published: List<String>,
    /** For a project that also has the Android library plugin: the source sets beside each Android component. */
    val shared: Map<AndroidCompilationName, List<String>>,
) {
    companion object {
        val NONE = MultiplatformSourceSets(emptyList(), emptyMap())

        fun of(model: KotlinMPPGradleModel): MultiplatformSourceSets {
            val (managed, own) = model.targets.partition(KotlinTarget::isManagedByComAndroidLibraryPlugin)
            // Gradle prefers the Android target of a dependency, and takes its JVM target when it has no Android one.
            val target =
                own.firstOrNull { it.platform == KotlinPlatform.ANDROID }
                    ?: own.firstOrNull { it.platform == KotlinPlatform.JVM }
            return MultiplatformSourceSets(
                published =
                    target
                        ?.compilations
                        .orEmpty()
                        .filter { it.name == KotlinCompilation.MAIN_COMPILATION_NAME }
                        .flatMap { it.sourceSetNames() },
                shared =
                    managed.flatMap(KotlinTarget::compilations).associate {
                        AndroidCompilationName(it.name) to it.sourceSetNames()
                    },
            )
        }

        /** The Android library plugin compiles its own source sets, and they belong to the Android component. */
        private fun KotlinCompilation.sourceSetNames(): List<String> =
            allSourceSets.filterNot { it.isManagedByComAndroidLibraryPlugin }.map { it.name }
    }
}

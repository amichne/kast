package io.github.amichne.kast.runtime.hosted.workspace.android

import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import io.github.amichne.kast.workspace.gradle.android.AndroidCompilationName
import io.github.amichne.kast.workspace.gradle.android.AndroidComponent
import io.github.amichne.kast.workspace.gradle.android.AndroidComponentKind
import io.github.amichne.kast.workspace.gradle.android.AndroidDependency
import io.github.amichne.kast.workspace.gradle.android.AndroidJavaLevel
import io.github.amichne.kast.workspace.gradle.android.AndroidProjectModel
import io.github.amichne.kast.workspace.gradle.android.AndroidSourceScope
import io.github.amichne.kast.workspace.gradle.android.GradleIdentityPath
import io.github.amichne.kast.workspace.gradle.android.JvmProjectPart
import java.io.File
import org.jetbrains.plugins.gradle.model.AbstractExternalDependency
import org.jetbrains.plugins.gradle.model.DefaultExternalLibraryDependency
import org.jetbrains.plugins.gradle.model.DefaultExternalProjectDependency
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceDirectorySet
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceSet
import org.jetbrains.plugins.gradle.model.DefaultFileCollectionDependency
import org.jetbrains.plugins.gradle.model.DefaultUnresolvedExternalDependency
import org.jetbrains.plugins.gradle.model.ExternalDependency

/**
 * Describe each component as a Gradle source set. IDEA makes a module, its roots, its outputs and its dependencies from
 * a source set, and Kast reads its scope from the same model, so an Android component then needs no path of its own.
 *
 * Two components can compile one directory, but IDEA gives a directory to one module. The first component owns it.
 */
internal fun AndroidProjectModel.Selected.sourceSets(
    project: GradleIdentityPath,
    projects: ImportedProjects,
): Map<String, DefaultExternalSourceSet> {
    val claimed = HashSet<File>()
    return components.associate { component ->
        val directories = SourceDirectories.claim(component, claimed)
        component.compilation.value to component.sourceSet(project, projects, directories, languageLevel)
    }
}

/** The source that the build declares outside the selected variant, by the source set that declares it. */
internal fun AndroidProjectModel.Selected.unselectedSourceSets(): Map<String, DefaultExternalSourceSet> =
    unselected
        .groupBy { it.sourceSet }
        .mapValues { (sourceSet, declared) ->
            DefaultExternalSourceSet().also { imported ->
                imported.name = sourceSet
                imported.compilerArguments = emptyList()
                for ((scope, sources) in declared.groupBy { it.scope }) {
                    val directories = DefaultExternalSourceDirectorySet()
                    directories.name = sourceSet
                    directories.srcDirs = sources.mapTo(LinkedHashSet()) { it.directory }
                    imported.addSource(scope.sourceTypes().authored, directories)
                }
            }
        }

private fun AndroidSourceScope.sourceTypes(): ComponentSourceTypes =
    when (this) {
        AndroidSourceScope.PRODUCTION -> PRODUCTION_TYPES
        AndroidSourceScope.TEST -> TEST_TYPES
    }

private class SourceDirectories(
    val authored: Set<File>,
    val generated: Set<File>,
    val resources: Set<File>,
) {
    companion object {
        fun claim(component: AndroidComponent, claimed: MutableSet<File>): SourceDirectories {
            fun unclaimed(directories: Set<File>) = directories.filterTo(LinkedHashSet(), claimed::add)
            return SourceDirectories(
                authored = unclaimed(component.directories.sources),
                generated = unclaimed(component.directories.generatedSources),
                resources = unclaimed(component.directories.resources),
            )
        }
    }
}

private fun AndroidComponent.sourceSet(
    project: GradleIdentityPath,
    projects: ImportedProjects,
    directories: SourceDirectories,
    languageLevel: AndroidJavaLevel,
): DefaultExternalSourceSet {
    val types = kind.sourceTypes()
    return DefaultExternalSourceSet().also { imported ->
        imported.name = compilation.value
        imported.artifacts = ArrayList(classes.outputs)
        // IDEA reads only the preview flag of `javac` from these, and Android has no preview language features.
        imported.compilerArguments = emptyList()
        when (languageLevel) {
            AndroidJavaLevel.Undeclared -> Unit
            is AndroidJavaLevel.Declared -> {
                imported.sourceCompatibility = languageLevel.source
                imported.targetCompatibility = languageLevel.target
            }
        }
        imported.addSource(types.authored, directorySet(directories.authored))
        imported.addSource(types.generated, directorySet(directories.generated))
        imported.addSource(types.resources, directorySet(directories.resources))
        imported.dependencies = dependencies(project, projects)
    }
}

private fun AndroidComponent.directorySet(directories: Set<File>): DefaultExternalSourceDirectorySet {
    val imported = DefaultExternalSourceDirectorySet()
    imported.name = compilation.value
    imported.srcDirs = directories
    imported.gradleOutputDirs = ArrayList(classes.outputs)
    classes.outputs.firstOrNull()?.let { imported.outputDir = it }
    return imported
}

private class ComponentSourceTypes(
    val authored: ExternalSystemSourceType,
    val generated: ExternalSystemSourceType,
    val resources: ExternalSystemSourceType,
)

private val PRODUCTION_TYPES =
    ComponentSourceTypes(
        ExternalSystemSourceType.SOURCE,
        ExternalSystemSourceType.SOURCE_GENERATED,
        ExternalSystemSourceType.RESOURCE,
    )

private val TEST_TYPES =
    ComponentSourceTypes(
        ExternalSystemSourceType.TEST,
        ExternalSystemSourceType.TEST_GENERATED,
        ExternalSystemSourceType.TEST_RESOURCE,
    )

private fun AndroidComponentKind.sourceTypes(): ComponentSourceTypes =
    when (this) {
        AndroidComponentKind.MAIN -> PRODUCTION_TYPES
        AndroidComponentKind.TEST_FIXTURES,
        AndroidComponentKind.UNIT_TEST,
        AndroidComponentKind.SCREENSHOT_TEST,
        AndroidComponentKind.ANDROID_TEST -> TEST_TYPES
    }

private fun AndroidComponent.dependencies(
    project: GradleIdentityPath,
    projects: ImportedProjects,
): List<ExternalDependency> {
    // A dependent component also compiles against the `R` classes of this one, so they are exported.
    val resourceClasses = classes.resourceClasses
    val generated = if (resourceClasses.isEmpty()) emptyList() else listOf(files(resourceClasses, exported = true))
    val shared = projects.shared(project, compilation).map { projects.module(project, it) }
    val boot = if (platform.isEmpty()) emptyList() else listOf(files(platform, exported = false))
    val classpath = generated + shared + dependencies.flatMap { it.imported(projects) } + boot
    classpath.forEachIndexed { order, dependency ->
        dependency.scope = "COMPILE"
        dependency.classpathOrder = order
    }
    return classpath
}

private fun files(files: Collection<File>, exported: Boolean): AbstractExternalDependency =
    DefaultFileCollectionDependency(ArrayList(files)).also { it.exported = exported }

/**
 * IDEA joins library entries that have the same coordinates, so an archive with more than one jar stays one library.
 */
private fun AndroidDependency.imported(projects: ImportedProjects): List<AbstractExternalDependency> =
    when (this) {
        is AndroidDependency.Library ->
            classes.map { archive ->
                DefaultExternalLibraryDependency().also { imported ->
                    imported.group = group
                    imported.name = name
                    imported.version = version
                    imported.file = archive
                }
            }
        is AndroidDependency.Files -> listOf(files(classes, exported = false))
        is AndroidDependency.Component -> projects.modules(project, compilation)
        is AndroidDependency.JvmProject ->
            when (part) {
                JvmProjectPart.MAIN ->
                    projects.published(project, "main").map { projects.module(project, it, artifacts) }
                JvmProjectPart.TEST_FIXTURES -> listOf(projects.module(project, "testFixtures", artifacts))
            }
        is AndroidDependency.Unresolved ->
            listOf(
                DefaultUnresolvedExternalDependency().also { imported ->
                    imported.name = name
                    imported.failureMessage = cause
                }
            )
    }

private fun ImportedProjects.modules(
    project: GradleIdentityPath,
    compilation: AndroidCompilationName,
): List<AbstractExternalDependency> =
    (listOf(compilation.value) + shared(project, compilation)).map { module(project, it) }

/** The modules that a multiplatform source set compiles against when it depends on the Android project [selected]. */
internal fun ImportedProjects.mainModules(
    project: GradleIdentityPath,
    selected: AndroidProjectModel.Selected,
): List<ExternalDependency> =
    modules(project, AndroidComponentKind.MAIN.compilation(selected.variant)).onEach { it.scope = "COMPILE" }

internal fun platformClasspath(files: List<File>, order: Int): ExternalDependency =
    files(files, exported = false).also { imported ->
        imported.scope = "COMPILE"
        imported.classpathOrder = order
    }

/**
 * IDEA finds the module of a project dependency by the path of its project and the name of its source set. It joins two
 * dependencies that have the same coordinates. The path is the group because `:search:api` and `:topic:api` have the
 * same name, and the source set is the classifier because one component can depend on several of a project.
 */
private fun ImportedProjects.module(
    project: GradleIdentityPath,
    sourceSet: String,
    artifacts: List<File> = emptyList(),
): AbstractExternalDependency =
    DefaultExternalProjectDependency().also { imported ->
        imported.group = project.value
        imported.name = name(project)
        imported.classifier = sourceSet
        imported.projectPath = project.value
        imported.configurationName = sourceSet
        imported.projectDependencyArtifacts = ArrayList(artifacts)
        imported.projectDependencyArtifactsSources = ArrayList()
    }

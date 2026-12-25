package io.github.amichne.kast.runtime.hosted.workspace.android

import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.ContentRootData
import com.intellij.openapi.externalSystem.model.project.ExternalSystemSourceType
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import com.intellij.openapi.util.Pair
import io.github.amichne.kast.workspace.gradle.android.AndroidBootClasspath
import io.github.amichne.kast.workspace.gradle.android.AndroidCompilationName
import io.github.amichne.kast.workspace.gradle.android.AndroidComponent
import io.github.amichne.kast.workspace.gradle.android.AndroidProjectModel
import io.github.amichne.kast.workspace.gradle.android.GradleIdentityPath
import org.gradle.tooling.model.idea.IdeaModule
import org.jetbrains.kotlin.gradle.idea.tcs.IdeaKotlinProjectArtifactDependency
import org.jetbrains.kotlin.idea.gradle.configuration.KotlinSourceSetData
import org.jetbrains.kotlin.idea.gradle.configuration.kotlinSourceSetData
import org.jetbrains.kotlin.idea.gradleJava.configuration.KotlinMppGradleProjectResolver
import org.jetbrains.kotlin.idea.gradleTooling.KotlinMPPGradleModel
import org.jetbrains.kotlin.idea.projectModel.KotlinPlatform
import org.jetbrains.plugins.gradle.model.ExternalDependency
import org.jetbrains.plugins.gradle.model.ExternalSourceSet
import org.jetbrains.plugins.gradle.model.data.GradleSourceSetData
import org.jetbrains.plugins.gradle.service.project.GradleProjectResolver
import org.jetbrains.plugins.gradle.service.project.GradleProjectResolverUtil
import org.jetbrains.plugins.gradle.service.project.ProjectResolverContext
import org.jetbrains.plugins.gradle.util.GradleConstants

/**
 * The Android side of one multiplatform project. The Kotlin import describes every other part of such a project and
 * leaves the Android side to the Android plugin of the IDE, which Kast does not have.
 */
internal class MultiplatformAndroidModules(
    private val context: ProjectResolverContext,
    private val model: KotlinMPPGradleModel,
    private val gradleModule: IdeaModule,
    private val module: DataNode<ModuleData>,
    private val project: DataNode<ProjectData>,
) {
    /** The modules of the import by id, with the source set that IDEA made each one from. */
    private val imported: Map<String, Pair<DataNode<GradleSourceSetData>, ExternalSourceSet>> =
        project.getUserData(GradleProjectResolver.RESOLVED_SOURCE_SETS).orEmpty()

    /** Without this, Kotlin analyzes the module of an Android component as if its project had one platform. */
    fun describeToKotlin(selected: AndroidProjectModel.Selected) {
        val compilations =
            model.targets
                .filter { it.isManagedByComAndroidLibraryPlugin }
                .flatMap { it.compilations }
                .associateBy { AndroidCompilationName(it.name) }
        for ((component, node, _) in components(selected)) {
            val description =
                compilations[component.compilation]?.let { compilation ->
                    KotlinMppGradleProjectResolver.createSourceSetInfo(
                        model = model,
                        compilation = compilation,
                        gradleModule = gradleModule,
                        resolverCtx = context,
                    )
                }
            if (description != null) {
                description.moduleId = node.data.id
                description.dependsOn = description.dependsOn.filterTo(LinkedHashSet(), imported::containsKey)
                description.additionalVisible =
                    component.kind.friends.mapTo(LinkedHashSet()) { id(it.compilation(selected.variant)) }
                node.createChild(KotlinSourceSetData.KEY, KotlinSourceSetData(description))
            }
        }
    }

    fun addContentRoots(selected: AndroidProjectModel.Selected) {
        for ((_, node, sourceSet) in components(selected)) {
            for ((type, directories) in sourceSet.sources) {
                for (directory in directories.srcDirs) {
                    val root = ContentRootData(GradleConstants.SYSTEM_ID, directory.path)
                    root.storePath(ExternalSystemSourceType.from(type), directory.path)
                    node.createChild(ProjectKeys.CONTENT_ROOT, root)
                }
            }
        }
    }

    fun addComponentDependencies(selected: AndroidProjectModel.Selected) {
        for ((_, node, sourceSet) in components(selected)) addDependencies(node, sourceSet.dependencies)
    }

    fun addPlatform(platform: AndroidBootClasspath) {
        for (node in ExternalSystemApiUtil.findAll(module, GradleSourceSetData.KEY)) {
            val platforms = node.kotlinSourceSetData?.sourceSetInfo?.actualPlatforms?.platforms.orEmpty()
            if (platforms.isNotEmpty() && platforms.all { it == KotlinPlatform.ANDROID }) {
                addDependencies(node, listOf(platformClasspath(platform.files, order = node.children.size)))
            }
        }
    }

    /** The Kotlin import finds a project dependency by its archive, and an Android project gives it none. */
    fun addAndroidProjects(
        android: Map<GradleIdentityPath, AndroidProjectModel.Selected>,
        projects: ImportedProjects,
    ) {
        for (sourceSet in model.sourceSetsByName.keys) {
            val dependencies =
                model.dependencies
                    ?.get(sourceSet)
                    .orEmpty()
                    .filterIsInstance<IdeaKotlinProjectArtifactDependency>()
                    .map { GradleIdentityPath.of(it.coordinates.buildPath, it.coordinates.projectPath) }
                    .distinct()
                    .flatMap { path -> android[path]?.let { projects.mainModules(path, it) }.orEmpty() }
            imported[id(AndroidCompilationName(sourceSet))]?.let { addDependencies(it.first, dependencies) }
        }
    }

    private fun components(selected: AndroidProjectModel.Selected): List<ImportedComponent> =
        selected.components.mapNotNull { component ->
            imported[id(component.compilation)]?.let { ImportedComponent(component, it.first, it.second) }
        }

    private fun id(compilation: AndroidCompilationName): String = "${module.data.id}:${compilation.value}"

    private fun addDependencies(node: DataNode<GradleSourceSetData>, dependencies: Collection<ExternalDependency>) =
        GradleProjectResolverUtil.buildDependencies(
            context,
            imported,
            context.artifactsMap,
            node,
            dependencies,
            project,
        )

    private data class ImportedComponent(
        val component: AndroidComponent,
        val node: DataNode<GradleSourceSetData>,
        val sourceSet: ExternalSourceSet,
    )
}

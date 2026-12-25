package io.github.amichne.kast.runtime.hosted.workspace.android

import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.externalSystem.model.DataNode
import com.intellij.openapi.externalSystem.model.ProjectKeys
import com.intellij.openapi.externalSystem.model.project.ModuleData
import com.intellij.openapi.externalSystem.model.project.ProjectData
import com.intellij.openapi.externalSystem.util.ExternalSystemApiUtil
import io.github.amichne.kast.workspace.gradle.android.AndroidBootClasspath
import io.github.amichne.kast.workspace.gradle.android.AndroidBootClasspathBuilder
import io.github.amichne.kast.workspace.gradle.android.AndroidProjectModel
import io.github.amichne.kast.workspace.gradle.android.AndroidProjectModelProvider
import io.github.amichne.kast.workspace.gradle.android.GradleIdentityPath
import org.gradle.tooling.model.ProjectModel
import org.gradle.tooling.model.idea.IdeaModule
import org.gradle.tooling.model.idea.IdeaProject
import org.jetbrains.kotlin.idea.gradle.configuration.KotlinGradleProjectData
import org.jetbrains.kotlin.idea.gradle.configuration.KotlinGradleSourceSetData
import org.jetbrains.kotlin.idea.gradleJava.configuration.getMppModel
import org.jetbrains.kotlin.idea.gradleTooling.KotlinMPPGradleModel
import org.jetbrains.plugins.gradle.issue.GradleIssueFailure
import org.jetbrains.plugins.gradle.model.DefaultExternalProject
import org.jetbrains.plugins.gradle.model.DefaultExternalSourceSet
import org.jetbrains.plugins.gradle.model.ExternalProject
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider
import org.jetbrains.plugins.gradle.service.project.AbstractProjectResolverExtension

/**
 * Import the modules of an Android build. IDEA has no Android plugin here, and without one its Gradle import gives an
 * Android project no source set. This extension adds the source sets before IDEA makes modules from them.
 */
internal class AndroidGradleProjectResolver : AbstractProjectResolverExtension() {
    private var build = AndroidBuild(emptyMap(), ImportedProjects(emptyMap()))

    override fun getModelProvider(): ProjectImportModelProvider = AndroidProjectModelProvider()

    /** IDEA finds the model builders of the daemon in the archive of each class here. */
    override fun getToolingExtensionsClasses(): Set<Class<*>> = setOf(AndroidBootClasspathBuilder::class.java)

    /** IDEA calls this once for each import, before it makes the first module. */
    override fun populateProjectExtraModels(gradleProject: IdeaProject, ideProject: DataNode<ProjectData>) {
        build = readBuild()
        super.populateProjectExtraModels(gradleProject, ideProject)
    }

    override fun createModule(gradleModule: IdeaModule, projectDataNode: DataNode<ProjectData>): DataNode<ModuleData>? {
        val module = super.createModule(gradleModule, projectDataNode)
        val selected = build.selected(gradleModule)
        if (module != null && selected != null) {
            multiplatform(gradleModule, module, projectDataNode)?.describeToKotlin(selected)
        }
        return module
    }

    override fun populateModuleContentRoots(gradleModule: IdeaModule, ideModule: DataNode<ModuleData>) {
        super.populateModuleContentRoots(gradleModule, ideModule)
        val project = ExternalSystemApiUtil.findParent(ideModule, ProjectKeys.PROJECT)
        val selected = build.selected(gradleModule)
        if (project != null && selected != null) {
            shareInternalDeclarations(ideModule, selected)
            multiplatform(gradleModule, ideModule, project)?.addContentRoots(selected)
        }
    }

    override fun populateModuleDependencies(
        gradleModule: IdeaModule,
        ideModule: DataNode<ModuleData>,
        ideProject: DataNode<ProjectData>,
    ) {
        super.populateModuleDependencies(gradleModule, ideModule, ideProject)
        val modules = multiplatform(gradleModule, ideModule, ideProject)
        if (modules != null) {
            build.selected(gradleModule)?.let(modules::addComponentDependencies)
            modules.addAndroidProjects(build.android, build.projects)
            resolverCtx.getProjectModel(gradleModule, AndroidBootClasspath::class.java)?.let(modules::addPlatform)
        }
    }

    /**
     * IDEA has read every source set here, so one that this adds changes no module. The saved Gradle model then names
     * source that the build declares and that no module reads, and an answer can say that it does not cover that
     * source.
     */
    override fun resolveFinished(projectDataNode: DataNode<ProjectData>) {
        super.resolveFinished(projectDataNode)
        for (external in resolverCtx.allBuilds.flatMap { it.projects }.mapNotNull(::externalProject)) {
            build.android[external.identity()]?.let { selected ->
                changeSourceSets(external) { imported -> selected.unselectedSourceSets() + imported }
            }
        }
    }

    private fun externalProject(project: ProjectModel): ExternalProject? =
        resolverCtx.getProjectModel(project, ExternalProject::class.java)

    private fun multiplatform(
        gradleModule: IdeaModule,
        module: DataNode<ModuleData>,
        project: DataNode<ProjectData>,
    ): MultiplatformAndroidModules? =
        resolverCtx.getMppModel(gradleModule)?.let { model ->
            MultiplatformAndroidModules(
                context = resolverCtx,
                model = model,
                gradleModule = gradleModule,
                module = module,
                project = project,
            )
        }

    /**
     * The Kotlin model names the friends of a compilation only when it also names them as source sets. IDEA can run the
     * Kotlin extension around this one, so the Kotlin data of a module is complete only after every `createModule`.
     */
    private fun shareInternalDeclarations(module: DataNode<ModuleData>, selected: AndroidProjectModel.Selected) {
        val friends =
            selected.components.associate { component ->
                component.compilation.value to
                    component.kind.friends.map { it.compilation(selected.variant).value }.toSet()
            }
        for (project in ExternalSystemApiUtil.findAll(module, KotlinGradleProjectData.KEY)) {
            for (compilation in ExternalSystemApiUtil.findAll(project, KotlinGradleSourceSetData.KEY)) {
                compilation.data.additionalVisibleSourceSets += friends[compilation.data.sourceSetName].orEmpty()
            }
        }
    }

    private fun AndroidBuild.selected(gradleModule: IdeaModule): AndroidProjectModel.Selected? =
        resolverCtx.getProjectModel(gradleModule, ExternalProject::class.java)?.let { android[it.identity()] }

    private fun readBuild(): AndroidBuild {
        val described =
            resolverCtx.allBuilds
                .flatMap { it.projects }
                .mapNotNull { project ->
                    externalProject(project)?.let { project to it }
                }
        val projects =
            ImportedProjects(
                described.associate { (project, external) ->
                    val multiplatform = resolverCtx.getProjectModel(project, KotlinMPPGradleModel::class.java)
                    external.identity() to
                        ImportedProject(
                            external.name,
                            multiplatform?.let(MultiplatformSourceSets::of) ?: MultiplatformSourceSets.NONE,
                        )
                }
            )
        val android = LinkedHashMap<GradleIdentityPath, AndroidProjectModel.Selected>()
        for ((project, external) in described) {
            when (val model = resolverCtx.getProjectModel(project, AndroidProjectModel::class.java)) {
                null -> Unit
                is AndroidProjectModel.Unavailable ->
                    LOG.warn(
                        "kast_android_import project=${external.identityPath} cause=${model.cause} " +
                            "detail=${model.detail}"
                    )
                is AndroidProjectModel.Rejected -> reject(external, model.error.toString())
                is AndroidProjectModel.Selected -> {
                    changeSourceSets(external) { it + model.sourceSets(external.identity(), projects) }
                    android[external.identity()] = model
                    LOG.info("kast_android_import project=${external.identityPath} variant=${model.variant.value}")
                }
            }
        }
        return AndroidBuild(android, projects)
    }

    /**
     * IDEA ends an import with a reported failure as a partial model. Without this report the import would succeed, and
     * nothing would say why the project is absent from it.
     */
    private fun reject(external: ExternalProject, reason: String) {
        val failure = GradleIssueFailure.createIssueFailure("Android project ${external.identityPath}: $reason")
        resolverCtx.reporter.failure(failure).report()
    }

    /** Only IDEA's one implementation can change. The import reports any other as a failure. */
    private fun changeSourceSets(
        external: ExternalProject,
        change: (Map<String, DefaultExternalSourceSet>) -> Map<String, DefaultExternalSourceSet>,
    ) =
        when (external) {
            is DefaultExternalProject -> {
                val imported = external.sourceSetModel
                imported.sourceSets = change(imported.sourceSets)
            }
            else -> reject(external, "IDEA model ${external.javaClass.name} cannot change its source sets")
        }

    private class AndroidBuild(
        val android: Map<GradleIdentityPath, AndroidProjectModel.Selected>,
        val projects: ImportedProjects,
    )

    private companion object {
        val LOG = logger<AndroidGradleProjectResolver>()

        fun ExternalProject.identity(): GradleIdentityPath = GradleIdentityPath(identityPath)
    }
}

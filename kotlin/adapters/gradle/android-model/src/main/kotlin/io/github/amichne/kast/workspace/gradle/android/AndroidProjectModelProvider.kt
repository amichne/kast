package io.github.amichne.kast.workspace.gradle.android

import com.android.builder.model.v2.ide.BasicVariant
import com.android.builder.model.v2.ide.ProjectType
import com.android.builder.model.v2.ide.Variant
import com.android.builder.model.v2.models.VariantDependencies
import com.intellij.gradle.toolingExtension.modelAction.GradleModelController
import java.io.File
import org.gradle.tooling.model.UnsupportedMethodException
import org.gradle.tooling.model.gradle.BasicGradleProject
import org.gradle.tooling.model.gradle.GradleBuild
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider
import org.jetbrains.plugins.gradle.model.ProjectImportModelProvider.GradleModelConsumer

/**
 * Report one [AndroidProjectModel] for each project that has the Android Gradle plugin. IDEA serializes this provider
 * and runs it in the Gradle daemon of the workspace, so this module keeps to the oldest Java that a daemon can have.
 */
class AndroidProjectModelProvider : ProjectImportModelProvider {
    override fun getName(): String = "KastAndroidProjectModel"

    override fun populateModels(
        modelController: GradleModelController,
        buildModels: Collection<GradleBuild>,
        modelConsumer: GradleModelConsumer,
    ) {
        val requests = AndroidPluginRequests(modelController)
        val described = targets(buildModels).map { target -> described(requests, target) }
        val models = AndroidVariantWalk(requests, described.filterIsInstance<DescribedTarget.Ready>()).models()
        fun consume(target: DescribedTarget, model: AndroidProjectModel) =
            modelConsumer.consumeProjectModel(target.project, model, AndroidProjectModel::class.java)
        for (target in described) {
            when (target) {
                is DescribedTarget.Ready ->
                    consume(target, explained(requests, target, models.getValue(target.identity)))
                is DescribedTarget.Broken ->
                    consume(
                        target,
                        explained(
                            requests,
                            target,
                            AndroidProjectModel.Unavailable(AndroidModelFailure.MODEL_FAILED, target.detail),
                        ),
                    )
                is DescribedTarget.WithoutModel -> {
                    consumeBootClasspath(requests, target, modelConsumer)
                    when (val error = reportedError(requests, target)) {
                        ReportedError.None -> Unit
                        is ReportedError.First -> consume(target, AndroidProjectModel.Rejected(error.message))
                    }
                }
            }
        }
    }

    private fun consumeBootClasspath(
        requests: AndroidPluginRequests,
        target: DescribedTarget.WithoutModel,
        modelConsumer: GradleModelConsumer,
    ) =
        when (val answer = requests.bootClasspath(target.project)) {
            is PluginAnswer.Model ->
                modelConsumer.consumeProjectModel(target.project, answer.value, AndroidBootClasspath::class.java)
            // The builder has already reported a failure to the import log.
            PluginAnswer.Absent,
            is PluginAnswer.Failed -> Unit
        }

    override fun equals(other: Any?): Boolean = other is AndroidProjectModelProvider

    override fun hashCode(): Int = AndroidProjectModelProvider::class.java.hashCode()

    private companion object {
        private const val serialVersionUID = 1L
    }
}

/** An error of the build that the plugin reports for a project. */
private sealed interface ReportedError {
    data object None : ReportedError

    class First(val message: String) : ReportedError
}

private fun reportedError(requests: AndroidPluginRequests, target: DescribedTarget): ReportedError =
    when (val errors = requests.errors(target.project)) {
        is PluginAnswer.Model -> errors.value.firstOrNull()?.let(ReportedError::First) ?: ReportedError.None
        PluginAnswer.Absent,
        is PluginAnswer.Failed -> ReportedError.None
    }

/** A project that Kast cannot import has its reason in the error of the plugin, if the plugin reports one. */
private fun explained(
    requests: AndroidPluginRequests,
    target: DescribedTarget,
    model: AndroidProjectModel,
): AndroidProjectModel =
    when (model) {
        is AndroidProjectModel.Selected,
        is AndroidProjectModel.Rejected -> model
        is AndroidProjectModel.Unavailable ->
            when (val error = reportedError(requests, target)) {
                ReportedError.None -> model
                is ReportedError.First -> AndroidProjectModel.Rejected(error.message)
            }
    }

internal sealed interface DescribedTarget {
    val project: BasicGradleProject

    class Ready(
        override val project: BasicGradleProject,
        val identity: GradleIdentityPath,
        val order: VariantOrder,
        val variants: List<DeclaredVariant>,
        val defaults: VariantDefaults,
        val plugin: PluginProject,
    ) : DescribedTarget

    class Broken(override val project: BasicGradleProject, val detail: String) : DescribedTarget

    /** No Android plugin, or the multiplatform one, which serves no model of its variants. */
    class WithoutModel(override val project: BasicGradleProject) : DescribedTarget
}

/** An application decides the variants of its libraries, so Kast selects the variant of an application first. */
internal enum class VariantOrder {
    APPLICATION,
    FEATURE,
    LIBRARY,
    TEST,
}

private class GradleTarget(val project: BasicGradleProject, val identity: GradleIdentityPath)

private fun targets(builds: Collection<GradleBuild>): List<GradleTarget> = builds.flatMapIndexed { index, build ->
    val name = if (index == 0) ":" else build.buildIdentifier.rootDir.name
    build.projects.map { project -> GradleTarget(project, identity(name, project)) }
}

private fun identity(build: String, project: BasicGradleProject): GradleIdentityPath =
    try {
        GradleIdentityPath.of(":", project.buildTreePath)
    } catch (_: UnsupportedMethodException) {
        GradleIdentityPath.of(build, project.path)
    }

private fun described(requests: AndroidPluginRequests, target: GradleTarget): DescribedTarget {
    val answer = attempt {
        requests.project(target.project).then { plugin ->
            PluginAnswer.Model(
                DescribedTarget.Ready(
                    project = target.project,
                    identity = target.identity,
                    order = plugin.basic.projectType.order(),
                    variants =
                        plugin.basic.variants.map { DeclaredVariant(AndroidVariantName(it.name), it.qualifiers()) },
                    defaults = plugin.dsl.defaults(),
                    plugin = plugin,
                )
            )
        }
    }
    return when (answer) {
        is PluginAnswer.Model -> answer.value
        PluginAnswer.Absent -> DescribedTarget.WithoutModel(target.project)
        is PluginAnswer.Failed -> DescribedTarget.Broken(target.project, answer.detail)
    }
}

private fun ProjectType.order(): VariantOrder =
    when (this) {
        ProjectType.APPLICATION -> VariantOrder.APPLICATION
        ProjectType.DYNAMIC_FEATURE -> VariantOrder.FEATURE
        ProjectType.LIBRARY,
        ProjectType.FUSED_LIBRARY -> VariantOrder.LIBRARY
        ProjectType.TEST -> VariantOrder.TEST
    }

/** The chosen variant of one project, with dependencies that still name other projects by their identity. */
private class ResolvedProject(
    val variant: AndroidVariantName,
    val languageLevel: AndroidJavaLevel,
    val components: List<ResolvedComponent>,
    val unselected: List<AndroidUnselectedSource>,
)

private class ResolvedComponent(
    val declared: DeclaredComponent,
    val platform: List<File>,
    val dependencies: List<ResolvedDependency>,
)

private sealed interface ProjectOutcome {
    class Resolved(val project: ResolvedProject) : ProjectOutcome

    class Unavailable(val model: AndroidProjectModel.Unavailable) : ProjectOutcome
}

/** Select variants from the applications down, so that a library has the variant that its consumer compiles against. */
internal class AndroidVariantWalk(
    private val requests: AndroidPluginRequests,
    private val targets: List<DescribedTarget.Ready>,
) {
    private val outcomes = LinkedHashMap<GradleIdentityPath, ProjectOutcome>()

    fun models(): Map<GradleIdentityPath, AndroidProjectModel> {
        resolveAll()
        val variants = outcomes.mapValues { (_, outcome) -> outcome.componentNames() }
        return outcomes.mapValues { (identity, outcome) ->
            when (outcome) {
                is ProjectOutcome.Unavailable -> outcome.model
                is ProjectOutcome.Resolved -> outcome.project.imported(identity, variants)
            }
        }
    }

    private fun resolveAll() {
        val pending = targets.sortedBy { it.order }.associateByTo(LinkedHashMap()) { it.identity }
        val requested = LinkedHashMap<GradleIdentityPath, VariantRequest>()
        while (pending.isNotEmpty()) {
            val identity = requested.keys.firstOrNull { it in pending } ?: pending.keys.first()
            val target = pending.remove(identity) ?: continue
            val outcome = resolve(target, requested[identity] ?: VariantRequest.Unrequested)
            outcomes[identity] = outcome
            for (dependency in outcome.projects()) {
                if (dependency.identity !in requested)
                    requested[dependency.identity] = VariantRequest.Resolved(dependency.qualifiers)
            }
        }
    }

    private fun resolve(target: DescribedTarget.Ready, request: VariantRequest): ProjectOutcome =
        when (val selection = selectVariant(target.variants, target.defaults, request)) {
            VariantSelection.NoVariant -> unavailable(AndroidModelFailure.NO_VARIANT, "")
            is VariantSelection.Chosen -> resolve(target, selection.variant)
        }

    private fun resolve(target: DescribedTarget.Ready, variant: AndroidVariantName): ProjectOutcome {
        val basic = target.plugin.basic.variants.firstOrNull { it.name == variant.value }
        val compiled = target.plugin.project.variants.firstOrNull { it.name == variant.value }
        if (basic == null || compiled == null)
            return unavailable(AndroidModelFailure.VARIANT_UNAVAILABLE, variant.value)
        val answer = attempt {
            requests.dependencies(target.project, variant).then { dependencies ->
                PluginAnswer.Model(target.resolved(basic, compiled, dependencies))
            }
        }
        return when (answer) {
            is PluginAnswer.Model -> ProjectOutcome.Resolved(answer.value)
            PluginAnswer.Absent -> unavailable(AndroidModelFailure.DEPENDENCIES_UNAVAILABLE, variant.value)
            is PluginAnswer.Failed -> unavailable(AndroidModelFailure.MODEL_FAILED, answer.detail)
        }
    }
}

private fun unavailable(cause: AndroidModelFailure, detail: String): ProjectOutcome =
    ProjectOutcome.Unavailable(AndroidProjectModel.Unavailable(cause, detail))

private fun DescribedTarget.Ready.resolved(
    basic: BasicVariant,
    compiled: Variant,
    dependencies: VariantDependencies,
): ResolvedProject {
    val declared = declaredComponents(plugin.basic, basic, compiled)
    val resolved = dependencies.artifacts().mapValues { it.value.resolved(dependencies.libraries) }
    val tested =
        compiled.testedTargetVariant?.let { variant ->
            ResolvedDependency.Project(
                identity = identity.sibling(project, variant.targetProjectPath),
                qualifiers = emptySet(),
                part = JvmProjectPart.MAIN,
                artifacts = emptyList(),
            )
        }
    val platform = plugin.basic.bootClasspath.toList()
    val options = plugin.project.javaCompileOptions
    return ResolvedProject(
        variant = AndroidVariantName(basic.name),
        languageLevel =
            if (options == null) AndroidJavaLevel.Undeclared
            else AndroidJavaLevel.Declared(options.sourceCompatibility, options.targetCompatibility),
        components =
            declared.map { ResolvedComponent(it, platform, listOfNotNull(tested) + resolved[it.kind].orEmpty()) },
        unselected = unselectedSources(plugin.basic, declared),
    )
}

/** The plugin names the tested project by its path in the same build. */
private fun GradleIdentityPath.sibling(project: BasicGradleProject, path: String): GradleIdentityPath =
    GradleIdentityPath.of(value.removeSuffix(project.path.trimEnd(':')), path)

private fun ProjectOutcome.projects(): List<ResolvedDependency.Project> =
    when (this) {
        is ProjectOutcome.Resolved ->
            project.components.flatMap { it.dependencies.filterIsInstance<ResolvedDependency.Project>() }
        is ProjectOutcome.Unavailable -> emptyList()
    }

private fun ProjectOutcome.componentNames(): Map<AndroidComponentKind, AndroidCompilationName> =
    when (this) {
        is ProjectOutcome.Resolved -> project.components.associate { it.declared.kind to it.declared.compilation }
        is ProjectOutcome.Unavailable -> emptyMap()
    }

private fun ResolvedProject.imported(
    identity: GradleIdentityPath,
    components: Map<GradleIdentityPath, Map<AndroidComponentKind, AndroidCompilationName>>,
): AndroidProjectModel {
    val own = components[identity].orEmpty()
    return AndroidProjectModel.Selected(
        variant = variant,
        languageLevel = languageLevel,
        components =
            this.components.map { component ->
                val tested = component.declared.kind.tested().mapNotNull { own[it] }
                component.declared.imported(
                    platform = component.platform,
                    dependencies =
                        tested.map { AndroidDependency.Component(identity, it) } +
                            component.dependencies.map { it.bound(components) },
                )
            },
        unselected = unselected,
    )
}

/** The plugin leaves these components of the same project out of the classpath that it reports. */
private fun AndroidComponentKind.tested(): List<AndroidComponentKind> =
    when (this) {
        AndroidComponentKind.MAIN -> emptyList()
        AndroidComponentKind.TEST_FIXTURES -> listOf(AndroidComponentKind.MAIN)
        AndroidComponentKind.UNIT_TEST,
        AndroidComponentKind.SCREENSHOT_TEST,
        AndroidComponentKind.ANDROID_TEST -> listOf(AndroidComponentKind.TEST_FIXTURES, AndroidComponentKind.MAIN)
    }

private fun ResolvedDependency.bound(
    components: Map<GradleIdentityPath, Map<AndroidComponentKind, AndroidCompilationName>>
): AndroidDependency =
    when (this) {
        is ResolvedDependency.External -> dependency
        is ResolvedDependency.Project -> {
            val kind =
                when (part) {
                    JvmProjectPart.MAIN -> AndroidComponentKind.MAIN
                    JvmProjectPart.TEST_FIXTURES -> AndroidComponentKind.TEST_FIXTURES
                }
            when (val compilation = components[identity]?.get(kind)) {
                null -> AndroidDependency.JvmProject(identity, part, artifacts)
                else -> AndroidDependency.Component(identity, compilation)
            }
        }
    }

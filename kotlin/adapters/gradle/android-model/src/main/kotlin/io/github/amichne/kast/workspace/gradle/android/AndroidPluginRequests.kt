package io.github.amichne.kast.workspace.gradle.android

import com.android.builder.model.v2.ide.SyncIssue
import com.android.builder.model.v2.models.AndroidDsl
import com.android.builder.model.v2.models.AndroidProject
import com.android.builder.model.v2.models.BasicAndroidProject
import com.android.builder.model.v2.models.ModelBuilderParameter
import com.android.builder.model.v2.models.ProjectSyncIssues
import com.android.builder.model.v2.models.VariantDependencies
import com.intellij.gradle.toolingExtension.modelAction.GradleModelController
import org.gradle.tooling.model.UnsupportedMethodException
import org.gradle.tooling.model.gradle.BasicGradleProject

/** Answer of one request to the Android Gradle plugin. */
internal sealed interface PluginAnswer<out T> {
    class Model<T>(val value: T) : PluginAnswer<T>

    /** The project has no such model. For the first request, it has no Android plugin that serves these models. */
    object Absent : PluginAnswer<Nothing>

    class Failed(val detail: String) : PluginAnswer<Nothing>
}

/** The models that the Android Gradle plugin describes a project with. */
internal class PluginProject(
    val basic: BasicAndroidProject,
    val project: AndroidProject,
    val dsl: AndroidDsl,
)

/** The one place that asks the Android Gradle plugin for a model. A failed request never fails the import. */
internal class AndroidPluginRequests(private val controller: GradleModelController) {
    fun project(target: BasicGradleProject): PluginAnswer<PluginProject> = request {
        controller.fetchModelOrNull(target, BasicAndroidProject::class.java)
    }
        .then { basic ->
            request { controller.fetchModelOrNull(target, AndroidProject::class.java) }
                .then { project ->
                    request { controller.fetchModelOrNull(target, AndroidDsl::class.java) }
                        .then { dsl -> PluginAnswer.Model(PluginProject(basic, project, dsl)) }
                }
        }

    /** [AndroidBootClasspathBuilder] answers this request in the class loader of IDEA's Gradle extension. */
    fun bootClasspath(target: BasicGradleProject): PluginAnswer<AndroidBootClasspath> = request {
        controller.fetchModelOrNull(target, AndroidBootClasspath::class.java)
    }
        .then { model -> PluginAnswer.Model(ImportedBootClasspath(ArrayList(model.files))) }

    /** Kast reads source, so it asks for no runtime classpath and for no source or documentation archive. */
    fun dependencies(target: BasicGradleProject, variant: AndroidVariantName): PluginAnswer<VariantDependencies> =
        request {
            controller.fetchModelOrNull(target, VariantDependencies::class.java, ModelBuilderParameter::class.java) {
                parameter ->
                parameter.variantName = variant.value
                parameter.dontBuildRuntimeClasspath = true
                parameter.dontBuildUnitTestRuntimeClasspath = true
                parameter.dontBuildScreenshotTestRuntimeClasspath = true
                parameter.dontBuildAndroidTestRuntimeClasspath = true
                parameter.dontBuildTestFixtureRuntimeClasspath = true
                parameter.dontBuildHostTestRuntimeClasspath = HOST_TESTS_WITHOUT_RUNTIME
                parameter.additionalArtifactsInModel = false
            }
        }

    /**
     * The errors that the plugin found in the build, in its own words. It collects them while it makes the other
     * models, so ask for them last. A project can have them and no other model, for example without an Android SDK.
     */
    fun errors(target: BasicGradleProject): PluginAnswer<List<String>> = request {
        controller.fetchModelOrNull(target, ProjectSyncIssues::class.java)
    }
        .then { model ->
            attempt {
                PluginAnswer.Model(
                    model.syncIssues.filter { it.severity == SyncIssue.SEVERITY_ERROR }.map(SyncIssue::message)
                )
            }
        }

    private fun <T : Any> request(fetch: () -> T?): PluginAnswer<T> = attempt {
        when (val model = fetch()) {
            null -> PluginAnswer.Absent
            else -> PluginAnswer.Model(model)
        }
    }

    private companion object {
        /** The plugin looks up these keys by the suffix of the component. */
        val HOST_TESTS_WITHOUT_RUNTIME: Map<String, Boolean> = hashMapOf("UnitTest" to true, "ScreenshotTest" to true)
    }
}

internal inline fun <T, R> PluginAnswer<T>.then(next: (T) -> PluginAnswer<R>): PluginAnswer<R> =
    when (this) {
        is PluginAnswer.Model -> next(value)
        PluginAnswer.Absent -> PluginAnswer.Absent
        is PluginAnswer.Failed -> this
    }

/**
 * Contain a failure of the plugin or of its model. A model is a proxy that converts each property on access, so reading
 * one can fail as the request can.
 */
@Suppress("TooGenericExceptionCaught") // A Gradle plugin can throw any unchecked exception; the failure stays typed.
internal fun <T> attempt(read: () -> PluginAnswer<T>): PluginAnswer<T> =
    try {
        read()
    } catch (failure: RuntimeException) {
        PluginAnswer.Failed(rootCause(failure))
    }

/** Read a property that older versions of the Android Gradle plugin do not have. */
internal inline fun <T> sinceNewerPlugin(read: () -> T, older: () -> T): T =
    try {
        read()
    } catch (_: UnsupportedMethodException) {
        older()
    }

private fun rootCause(failure: Throwable): String {
    val causes = generateSequence(failure) { it.cause }.take(MAXIMUM_CAUSES).toList()
    return causes.last().toString()
}

private const val MAXIMUM_CAUSES = 64

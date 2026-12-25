package io.github.amichne.kast.workspace.gradle.android

import java.io.File
import java.io.Serializable
import org.gradle.api.Project
import org.gradle.api.file.RegularFile
import org.gradle.api.provider.Provider
import org.jetbrains.plugins.gradle.tooling.Message
import org.jetbrains.plugins.gradle.tooling.ModelBuilderContext
import org.jetbrains.plugins.gradle.tooling.ModelBuilderService

/**
 * The Android platform of a multiplatform library, in classpath order. The plugin
 * `com.android.kotlin.multiplatform.library` serves no [AndroidProjectModel], and the Kotlin plugin describes its
 * source sets completely apart from this platform.
 */
interface AndroidBootClasspath : Serializable {
    val files: List<File>
}

internal class ImportedBootClasspath(override val files: List<File>) : AndroidBootClasspath {
    private companion object {
        private const val serialVersionUID = 1L
    }
}

/**
 * IDEA loads this service into the Gradle daemon and asks it for the model of each project. The classes of the Android
 * plugin belong to the class loader of the project, so this service reaches its public variant API by name.
 */
class AndroidBootClasspathBuilder : ModelBuilderService {
    override fun canBuild(modelName: String): Boolean = modelName == AndroidBootClasspath::class.java.name

    /** Gradle's own contract: a project that has no such model gives null. */
    override fun buildAll(modelName: String, project: Project): Any? =
        if (project.pluginManager.hasPlugin(MULTIPLATFORM_LIBRARY)) project.bootClasspath() else null

    /** Without its platform the project is still useful, so a failure here must not fail the import. */
    override fun reportErrorMessage(
        modelName: String,
        project: Project,
        context: ModelBuilderContext,
        exception: Exception,
    ) =
        context.messageReporter
            .createMessage()
            .withGroup(this)
            .withKind(Message.Kind.WARNING)
            .withTitle("Android platform not read")
            .withText("Kast cannot read the Android platform of ${project.displayName}")
            .withException(exception)
            .reportMessage(project)

    private companion object {
        private const val serialVersionUID = 1L
        private const val MULTIPLATFORM_LIBRARY = "com.android.kotlin.multiplatform.library"
    }
}

/** `androidComponents.sdkComponents.bootClasspath`, a `Provider<List<RegularFile>>`. */
private fun Project.bootClasspath(): AndroidBootClasspath {
    val components = extensions.getByName("androidComponents")
    val declared = components.property("getSdkComponents").property("getBootClasspath") as? Provider<*>
    val files = (declared?.get() as? List<*>).orEmpty().filterIsInstance<RegularFile>().map(RegularFile::getAsFile)
    return ImportedBootClasspath(files)
}

private fun Any.property(getter: String): Any = javaClass.getMethod(getter).invoke(this)

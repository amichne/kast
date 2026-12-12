package support.architecture.layout

import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.initialization.ProjectDescriptor
import org.gradle.api.initialization.Settings

/** Check the final descriptors, including implicit grouping parents and remapped directories. */
class KastProjectLayout : Plugin<Settings> {
    override fun apply(settings: Settings) {
        settings.gradle.settingsEvaluated {
            val root = rootDir.toPath().normalize()
            for (descriptor in rootProject.descendants()) {
                val id = descriptor.path
                if ("build" in id.split(':')) {
                    throw GradleException("Reserved project name 'build' in $id")
                }
                val directory = root.relativize(descriptor.projectDir.toPath().normalize())
                if (directory.any { it.toString() == "build" }) {
                    throw GradleException("Reserved output directory in $id at $directory")
                }
            }
        }
    }

    private fun ProjectDescriptor.descendants(): Sequence<ProjectDescriptor> =
        children.asSequence().flatMap { child -> sequenceOf(child) + child.descendants() }
}

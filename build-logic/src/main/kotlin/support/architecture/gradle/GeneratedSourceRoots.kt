package support.architecture.gradle

import java.nio.file.Path
import javax.inject.Inject
import org.gradle.api.GradleException
import org.gradle.api.Task
import org.gradle.api.file.Directory
import org.gradle.api.file.FileCollection
import org.gradle.api.model.ObjectFactory
import org.gradle.api.provider.Provider
import org.gradle.api.tasks.TaskProvider

/** Register a generated source root and wire the same producer into the consuming source set. */
abstract class GeneratedSourceRoots @Inject constructor(private val objects: ObjectFactory) {
    private val registrations = mutableListOf<Registration>()

    fun from(root: Provider<Directory>, producer: TaskProvider<out Task>): FileCollection {
        registrations += Registration(root, producer)
        return objects.fileCollection().from(root).builtBy(producer)
    }

    internal fun verified(output: Path): Set<Path> = registrations.mapTo(mutableSetOf()) { entry ->
        val source = entry.root.get().asFile.toPath().normalize()
        val producer = entry.producer.get()
        if (source == output || !source.startsWith(output) ||
            producer.outputs.files.files.none { it.toPath().normalize().startsWith(source) }
        ) {
            throw GradleException("Generated source $source must contain an output of ${producer.path} inside $output")
        }
        source
    }

    private data class Registration(
        val root: Provider<Directory>,
        val producer: TaskProvider<out Task>,
    )
}

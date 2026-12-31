package support.tasks

import java.io.ByteArrayOutputStream
import javax.inject.Inject
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.provider.ValueSource
import org.gradle.api.provider.ValueSourceParameters
import org.gradle.process.ExecOperations

/**
 * The trimmed standard output of a tool. The tool runs, and has to exist, only when a selected task needs its answer.
 * `providers.exec` reads its command line when the build script runs, so each build would need each tool.
 */
abstract class ToolAnswer @Inject constructor(private val execution: ExecOperations) :
    ValueSource<String, ToolAnswer.Parameters> {
    interface Parameters : ValueSourceParameters {
        val executable: Property<String>
        val arguments: ListProperty<String>
        val environment: MapProperty<String, String>
        val workingDirectory: DirectoryProperty
    }

    override fun obtain(): String {
        val answer = ByteArrayOutputStream()
        execution.exec {
            workingDir(parameters.workingDirectory)
            setEnvironment(parameters.environment.get())
            commandLine(listOf(parameters.executable.get()) + parameters.arguments.get())
            standardOutput = answer
        }
        return answer.toString(Charsets.UTF_8).trim()
    }
}

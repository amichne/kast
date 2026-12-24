package conventions

import conventions.syntax.KotlinScanRequest
import javax.inject.Inject
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.gradle.work.DisableCachingByDefault

/** Only DTO encoding and process launch occur in Gradle's classloader; compiler PSI stays in the child JVM. */
@DisableCachingByDefault(because = "Each concrete scan declares its own cacheability")
abstract class KotlinScanTask : DefaultTask() {
    @get:Inject protected abstract val execution: ExecOperations
    @get:Internal abstract val repositoryDirectory: DirectoryProperty
    // Tool caches create directories in the tree while other tasks run; only Kotlin files are evidence.
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val sourceFiles: ConfigurableFileCollection
    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val baselineFile: RegularFileProperty
    @get:Classpath abstract val parserClasspath: ConfigurableFileCollection
    @get:OutputFile abstract val reportFile: RegularFileProperty

    /** The scanner's entry in the child JVM. */
    @get:Input protected abstract val scanner: String

    /** What a person does after a rejection. */
    @get:Internal protected abstract val repair: String

    @TaskAction
    fun verify() {
        val root = repositoryDirectory.get().asFile
        val request =
            KotlinScanRequest(
                root = root.absolutePath,
                baseline = baselineFile.get().asFile.absolutePath,
                sources = sourceFiles.files.sortedBy { it.path }.map { it.relativeTo(root).invariantSeparatorsPath },
                report = reportFile.get().asFile.absolutePath,
            )
        val requestFile = temporaryDir.resolve("request.json")
        requestFile.writeText(Json.encodeToString(request))
        val result = execution.javaexec {
            classpath(parserClasspath)
            mainClass.set(scanner)
            args(requestFile.absolutePath)
            maxHeapSize = "1g"
            isIgnoreExitValue = true
        }
        if (result.exitValue != 0) throw GradleException("$name failed. Review ${reportFile.get().asFile} and $repair")
    }
}

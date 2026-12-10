package support.tasks

import java.io.ByteArrayOutputStream
import java.io.File
import org.gradle.api.GradleException
import org.gradle.api.logging.Logger
import org.gradle.process.ExecOperations

/** One resolved verification process: what runs, where, and with which environment. */
internal class VerificationCommand(
    val executable: File,
    val arguments: List<String>,
    val workingDirectory: File,
    val environment: Map<String, String>,
)

/** Runs [command], writes its combined output to [report], and fails the task on a nonzero exit. */
internal fun ExecOperations.examine(command: VerificationCommand, report: File, taskPath: String, logger: Logger) {
    report.parentFile.mkdirs()
    // A start failure must not leave a previous successful report at this path.
    report.delete()
    val output = ByteArrayOutputStream()
    val result = exec {
        executable(command.executable)
        args(command.arguments)
        workingDir(command.workingDirectory)
        setEnvironment(command.environment)
        standardOutput = output
        errorOutput = output
        isIgnoreExitValue = true
    }
    report.writeBytes(output.toByteArray())
    if (result.exitValue != 0) {
        logger.error(output.toString(Charsets.UTF_8))
        throw GradleException("$taskPath failed with exit code ${result.exitValue}. Report: $report")
    }
}

package conventions

import conventions.KotlinFileLengthBaseline.StaleRow
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.IgnoreEmptyDirectories
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Rejects a row that permits more lines than its file has. [KotlinFileLengthTask] rejects growth in one module; only a
 * check of the whole repository can see a row whose file is gone.
 */
@CacheableTask
abstract class VerifyFileLengthBaselineTask : DefaultTask() {
    @get:Internal abstract val repositoryDirectory: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    @get:IgnoreEmptyDirectories
    abstract val sourceFiles: ConfigurableFileCollection

    @get:InputFile @get:PathSensitive(PathSensitivity.RELATIVE) abstract val baselineFile: RegularFileProperty

    @get:OutputFile abstract val reportFile: RegularFileProperty

    @TaskAction
    fun verify() {
        val root = repositoryDirectory.get().asFile
        val lines = sourceFiles.files.associate { it.relativeTo(root).invariantSeparatorsPath to it.readLines().size }
        val findings =
            when (val admission = KotlinFileLengthBaseline.parse(baselineFile.get().asFile.readLines())) {
                is KotlinFileLengthBaseline.Admission.Accepted ->
                    admission.baseline.staleRows(lines).sortedBy { it.path }.map(::render)
                is KotlinFileLengthBaseline.Admission.Rejected ->
                    listOf("INVALID_BASELINE line ${admission.line}: ${admission.reason}")
            }
        val report = (findings + "File length baseline: ${lines.size} files, ${findings.size} violations.")
        reportFile.get().asFile.writeText(report.joinToString("\n", postfix = "\n"))
        if (findings.isNotEmpty()) throw GradleException(report.joinToString("\n"))
    }

    private fun render(row: StaleRow): String =
        when (row) {
            is StaleRow.Unmatched -> "STALE_FILE_LENGTH ${row.path}: no such source file. Delete the row."
            is StaleRow.WithinBudget ->
                "STALE_FILE_LENGTH ${row.path}: ${row.lines} lines obey the budget of ${row.budget.maximumLines}. " +
                    "Delete the row."
            is StaleRow.Loose ->
                "STALE_FILE_LENGTH ${row.path}: recorded ${row.recorded}, now ${row.lines}. Record ${row.lines}."
        }
}

fun Project.registerFileLengthBaselineVerification() {
    val verification =
        tasks.register("verifyFileLengthBaseline", VerifyFileLengthBaselineTask::class.java) {
            group = "verification"
            description = "Rejects a file-length row that permits more lines than its file has."
            repositoryDirectory.set(layout.projectDirectory)
            sourceFiles.from(
                fileTree(layout.projectDirectory.dir("kotlin")) {
                    KotlinFileBudget.entries.forEach { budget -> include("**/src/${budget.sourceSet}/**/*.kt") }
                    exclude(GradleBuildOutput())
                }
            )
            baselineFile.set(layout.projectDirectory.file("config/kotlin/file-length-baseline.tsv"))
            reportFile.set(layout.buildDirectory.file("reports/kotlin-file-length/baseline.txt"))
        }
    tasks
        .matching { task -> task.name == "check" || task.name == "productBuildGate" }
        .configureEach { dependsOn(verification) }
}

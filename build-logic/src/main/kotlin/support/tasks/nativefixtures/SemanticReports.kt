package support.tasks.nativefixtures

import org.gradle.api.Project
import org.gradle.api.file.FileCollection
import org.gradle.api.tasks.Exec
import org.gradle.api.tasks.testing.Test
import org.gradle.process.CommandLineArgumentProvider
import support.consumeProjectOutput

private const val REPORTS_VARIANT = "semanticTestReportElements"

/** Publish the producer's JUnit directory, including any build or report directory override. */
fun Project.publishSemanticReports() {
    val producer = tasks.named("semanticCoverageFixtureTest", Test::class.java)
    configurations.consumable(REPORTS_VARIANT) {
        // The nested report is a managed bean. Its directory alone carries no producing task.
        outgoing.artifact(producer.map { test -> test.reports.junitXml.outputLocation.get() }) { builtBy(producer) }
    }
}

/** Keep the reports separate so that identically named fixture results cannot overwrite each other. */
fun Project.semanticReportFiles(name: String, owner: String): FileCollection =
    files(consumeProjectOutput(name, owner, REPORTS_VARIANT))

fun Exec.requireSemanticReports(reports: FileCollection, suite: String? = null) {
    inputs.files(reports)
    argumentProviders.add(CommandLineArgumentProvider {
        reports.flatMap { directory ->
            val target = if (suite == null) directory else directory.resolve("TEST-$suite.xml")
            listOf("--junit", target.absolutePath)
        }
    })
}

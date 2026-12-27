package conventions

import org.gradle.api.Project
import org.gradle.api.file.FileCollection
import org.gradle.api.file.FileTreeElement
import org.gradle.api.specs.Spec
import org.gradle.api.tasks.TaskProvider

/** Shared registration is exercised by TestKit, including both root gate dependencies and excluded outputs. */
fun Project.registerJsonContractVerification(parserClasspath: FileCollection): TaskProvider<VerifyJsonContractsTask> =
    registerScan("verifyJsonContracts", VerifyJsonContractsTask::class.java, parserClasspath) {
        description =
            "Rejects new, changed, duplicated, or stale manual JSON contract expressions using Kotlin PSI syntax evidence."
        baselineFile.set(layout.projectDirectory.file("config/json-contracts/baseline.json"))
        reportFile.set(layout.buildDirectory.file("reports/json-contracts/report.json"))
    }

fun Project.registerClosedFlowVerification(parserClasspath: FileCollection): TaskProvider<VerifyClosedFlowTask> =
    registerScan("verifyClosedFlow", VerifyClosedFlowTask::class.java, parserClasspath) {
        description =
            "Rejects a jump that leaves a lambda or an expression, and a fallback that loses its reason, unless recorded."
        baselineFile.set(layout.projectDirectory.file("config/closed-flow/baseline.tsv"))
        reportFile.set(layout.buildDirectory.file("reports/closed-flow/report.txt"))
    }

private fun <T : KotlinScanTask> Project.registerScan(
    name: String,
    type: Class<T>,
    parserClasspath: FileCollection,
    configure: T.() -> Unit,
): TaskProvider<T> {
    val verification =
        tasks.register(name, type) {
            group = "verification"
            repositoryDirectory.set(layout.projectDirectory)
            sourceFiles.from(
                fileTree(layout.projectDirectory) {
                    include("**/*.kt", "**/*.kts")
                    exclude(GradleBuildOutput())
                    exclude(NestedCheckout(layout.projectDirectory.asFile))
                    // The gate ratchet and the rule evals keep prohibited programs here. No compilation reads them.
                    exclude("config/build-rules/kotlin/reject/**", "config/build-rules/changes/**")
                    exclude(
                        "**/.gradle/**",
                        "**/.kotlin/**",
                        "**/.git/**",
                        "**/.idea/**",
                        "**/out/**",
                        "**/node_modules/**",
                    )
                }
            )
            this.parserClasspath.from(parserClasspath)
            configure()
        }
    tasks.matching { it.name == "check" || it.name == "productBuildGate" }.configureEach { dependsOn(verification) }
    return verification
}

/**
 * A source module may be named `build`; only the `build` child of a Gradle project directory is output.
 * Mirrors the configuration-ingress scanner rule in packaging/internal/configuration/configuration_ingress.py.
 */
internal class GradleBuildOutput : Spec<FileTreeElement> {
    override fun isSatisfiedBy(element: FileTreeElement): Boolean =
        element.isDirectory &&
            element.name == "build" &&
            GRADLE_PROJECT_MARKERS.any { element.file.parentFile.resolve(it).isFile }
}

/**
 * A directory below the repository root with its own `.git` entry is another checkout, such as an agent worktree.
 * Mirrors the configuration-ingress scanner rule in packaging/internal/configuration/configuration_ingress.py.
 */
internal class NestedCheckout(private val repository: java.io.File) : Spec<FileTreeElement> {
    override fun isSatisfiedBy(element: FileTreeElement): Boolean =
        element.isDirectory && element.file != repository && element.file.resolve(".git").exists()
}

private val GRADLE_PROJECT_MARKERS = listOf("build.gradle.kts", "settings.gradle.kts", "build.gradle", "settings.gradle")

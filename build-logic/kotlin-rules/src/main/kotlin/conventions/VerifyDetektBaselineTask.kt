package conventions

import dev.detekt.gradle.DetektCreateBaselineTask
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.Directory
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.SourceSetContainer
import org.gradle.api.tasks.TaskAction
import org.gradle.kotlin.dsl.getByType
import org.gradle.kotlin.dsl.register
import org.gradle.kotlin.dsl.withType

/**
 * Rejects a recorded finding that the analysis no longer reports. Detekt ignores such an entry, so the same violation
 * could return without a report. An analysis that reads no source reports nothing, so it also fails here.
 */
@CacheableTask
abstract class VerifyDetektBaselineTask : DefaultTask() {
    @get:InputFile @get:PathSensitive(PathSensitivity.NONE) abstract val recorded: RegularFileProperty

    /** Empty when the analysis had no source. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val observed: ConfigurableFileCollection

    @get:OutputFile abstract val report: RegularFileProperty

    @TaskAction
    fun verify() {
        val recordedFile = recorded.get().asFile
        val baseline = findings(recordedFile, "CurrentIssues")
        val current = observed.files.filter(File::isFile).flatMap { findings(it, "CurrentIssues") }.toSet()
        // Detekt never recomputes this list, so an entry there would stay without a check.
        val permanent = findings(recordedFile, "ManuallySuppressedIssues").map { "PERMANENT_SUPPRESSION $it" }
        val stale = (baseline - current).map { "STALE_FINDING $it" }
        val lines = permanent + stale + "Detekt baseline: ${baseline.size} recorded, ${stale.size} stale."
        report.get().asFile.writeText(lines.joinToString("\n", postfix = "\n"))
        if (permanent.isNotEmpty() || stale.isNotEmpty())
            throw GradleException("Delete each of these entries from $recordedFile:\n${lines.joinToString("\n")}")
    }

    private fun findings(file: File, list: String): Set<String> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
        val lists = factory.newDocumentBuilder().parse(file).getElementsByTagName(list)
        return (0 until lists.length)
            .flatMap { index ->
                val entries = lists.item(index).childNodes
                (0 until entries.length).map(entries::item).filter { it.nodeName == "ID" }.map { it.textContent }
            }
            .toSet()
    }
}

/**
 * Compares each recorded baseline in [baselines] with the findings of its compilation.
 *
 * `detektBaseline<Compilation>` writes the findings of today into the build directory, not over the recorded ones.
 */
internal fun Project.rejectStaleFindings(baselines: Directory) {
    val typedAnalysis =
        tasks.withType<DetektCreateBaselineTask>().matching {
            it.name != "detektBaseline" && !it.name.endsWith("SourceSet")
        }
    typedAnalysis.configureEach {
        val compilation = name.removePrefix("detektBaseline")
        baseline.set(layout.buildDirectory.file("detekt-findings/${baselineName(compilation)}"))
    }
    plugins.withId("org.jetbrains.kotlin.jvm") {
        extensions.getByType<SourceSetContainer>().all {
            val compilation = name.replaceFirstChar(Char::uppercaseChar)
            val recordedFile = baselines.file(baselineName(compilation))
            // Without a recorded finding there is nothing to compare.
            if (recordedFile.asFile.isFile) {
                val verification =
                    tasks.register<VerifyDetektBaselineTask>("verifyDetektBaseline$compilation") {
                        group = "verification"
                        description = "Rejects a recorded Detekt finding that the analysis no longer reports."
                        recorded.set(recordedFile)
                        observed.from(typedAnalysis.matching { it.name == "detektBaseline$compilation" })
                        report.set(layout.buildDirectory.file("reports/detekt/baseline-$compilation.txt"))
                    }
                tasks.named("detekt") { dependsOn(verification) }
            }
        }
    }
}

private fun baselineName(compilation: String): String =
    "baseline-${compilation.replaceFirstChar(Char::lowercaseChar)}.xml"

package support.tasks.nativefixtures

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class SemanticReportsTest {
    @TempDir lateinit var root: Path

    @Test
    fun `the selected fixture owns its report path and is the only producer`() {
        val classpath = Path.of(SharedNativeFixtureIdea::class.java.protectionDomain.codeSource.location.toURI())
            .toString().replace("\\", "\\\\").replace("'", "\\'")
        val imports = """
            import support.tasks.nativefixtures.SemanticReportsKt
            buildscript { dependencies { classpath files('$classpath') } }
        """.trimIndent()
        root.resolve("settings.gradle").writeText(
            """
            rootProject.name = 'results'
            include ':a', ':b'
            project(':a').projectDir = file('nested/one')
            project(':b').projectDir = file('nested/two')
            """.trimIndent(),
        )
        for (directory in listOf("nested/one", "nested/two")) {
            val owner = root.resolve(directory).createDirectories()
            owner.resolve("build.gradle").writeText(
                """
                $imports
                apply plugin: 'java'
                tasks.register('semanticCoverageFixtureTest', Test) {
                    reports.junitXml.outputLocation = layout.projectDirectory.dir("custom results")
                }
                SemanticReportsKt.publishSemanticReports(project)
                """.trimIndent(),
            )
        }
        root.resolve("Report.java").writeText(
            """
            public class Report {
                public static void main(String[] args) {
                    for (String arg : args) System.out.println("argument=" + arg);
                }
            }
            """.trimIndent(),
        )
        root.resolve("build.gradle").writeText(
            """
            $imports
            def reports = SemanticReportsKt.semanticReportFiles(project, "reportsFromA", ":a")
            SemanticReportsKt.semanticReportFiles(project, "reportsFromB", ":b")
            tasks.register("collect", Exec) {
                commandLine new File(System.getProperty("java.home"), "bin/java"), file('Report.java')
                SemanticReportsKt.requireSemanticReports(it, reports, null)
            }
            """.trimIndent(),
        )
        val runner = GradleRunner.create().withProjectDir(root.toFile()).withArguments(
            "collect", "--offline", "--configuration-cache", "-Dorg.gradle.isolated-projects=true",
            "--max-workers=2", "--console=plain", "-Dorg.gradle.jvmargs=-Xmx512m -XX:ActiveProcessorCount=2",
        )
        repeat(2) { index ->
            val result = runner.build()
            if (index == 1) assertTrue(result.output.contains("Configuration cache entry reused."))
            assertEquals(
                listOf(":a:semanticCoverageFixtureTest"),
                result.tasks.map { it.path }.filter { it.endsWith(":semanticCoverageFixtureTest") },
            )
            assertEquals(
                listOf("argument=--junit", "argument=" + root.resolve("nested/one/custom results").toFile().canonicalPath),
                result.output.lines().filter { it.startsWith("argument=") },
            )
        }
    }
}

import java.nio.file.Files
import java.nio.file.Path
import kotlin.io.path.readText
import kotlin.io.path.writeText
import org.gradle.testkit.runner.BuildResult
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import support.tasks.SealedVerificationTask

class SealedVerificationTaskTest {
    @TempDir lateinit var scratch: Path

    private val cache by lazy { scratch.resolve("cache") }

    @Test
    fun `another checkout restores the result and a declared change reruns it`() {
        val producer = checkout("producer")
        val consumer = checkout("consumer")
        assertEquals(TaskOutcome.SUCCESS, run(producer, "examine").task(":examine")?.outcome)
        assertEquals("tool:first\n", report(producer, "examine"))

        assertEquals(TaskOutcome.FROM_CACHE, run(consumer, "examine").task(":examine")?.outcome)
        assertEquals("tool:first\n", report(consumer, "examine"))

        consumer.resolve("input.txt").writeText("second")
        assertEquals(TaskOutcome.SUCCESS, run(consumer, "examine").task(":examine")?.outcome)
        assertEquals("tool:second\n", report(consumer, "examine"))
    }

    @Test
    fun `an undeclared repository file is absent from the seal, so the command fails`() {
        val checkout = checkout("leak")
        val failure = runner(checkout, "leak").buildAndFail()
        assertEquals(TaskOutcome.FAILED, failure.task(":leak")?.outcome)
        assertTrue(report(checkout, "leak").contains("input.txt"), report(checkout, "leak"))
        assertTrue(Files.exists(checkout.resolve("input.txt")))
    }

    @Test
    fun `a command naming the repository by absolute path is refused before it starts`() {
        val checkout = checkout("absolute")
        val failure = runner(checkout, "absolute").buildAndFail()
        assertTrue(failure.output.contains("REPOSITORY_PATH_IN_ARGUMENT"), failure.output)
        assertTrue(Files.notExists(checkout.resolve("build/absolute.txt")))
    }

    @Test
    fun `a failed command keeps its diagnostics and is never restored as a success`() {
        val producer = checkout("failing-producer")
        val consumer = checkout("failing-consumer")
        listOf(producer, consumer).forEach { it.resolve("input.txt").writeText("reject") }
        assertEquals(TaskOutcome.FAILED, runner(producer, "examine").buildAndFail().task(":examine")?.outcome)
        assertTrue(report(producer, "examine").contains("rejected fixture"))
        assertEquals(TaskOutcome.FAILED, runner(consumer, "examine").buildAndFail().task(":examine")?.outcome)
    }

    private fun checkout(name: String): Path {
        val root = Files.createDirectories(scratch.resolve(name))
        val classes = Path.of(SealedVerificationTask::class.java.protectionDomain.codeSource.location.toURI())
        root.resolve("settings.gradle").writeText(
            """
            rootProject.name = 'sealed-verification-fixture'
            buildCache { local { directory = file('${cache.toString().replace("'", "\\'")}') } }
            """.trimIndent(),
        )
        root.resolve("input.txt").writeText("first")
        root.resolve("tool.sh").writeText(
            "set -e\n" +
                "if [ \"\$(cat input.txt)\" = reject ]; then echo 'rejected fixture' >&2; exit 7; fi\n" +
                "printf 'tool:'; cat input.txt; echo\n",
        )
        root.resolve("build.gradle").writeText(
            """
            buildscript { dependencies { classpath files('${classes.toString().replace("'", "\\'")}') } }
            def sealed = { String name, List<String> inputs, List<String> command ->
                tasks.register(name, support.tasks.SealedVerificationTask) {
                    sealedInputs.from(layout.projectDirectory)
                    sealedInputs.include(inputs)
                    executableFile = file('/bin/sh')
                    arguments = command
                    environmentVariables.put('PATH', '/usr/bin:/bin')
                    reportFile = layout.buildDirectory.file(name + '.txt')
                }
            }
            sealed('examine', ['input.txt', 'tool.sh'], ['tool.sh'])
            sealed('leak', ['tool.sh'], ['tool.sh'])
            sealed('absolute', ['input.txt', 'tool.sh'], [file('tool.sh').absolutePath])
            """.trimIndent(),
        )
        return root
    }

    private fun runner(root: Path, task: String): GradleRunner = GradleRunner.create()
        .withProjectDir(root.toFile())
        .withArguments(task, "--build-cache", "--configuration-cache", "--no-watch-fs", "--console=plain", "--max-workers=2")

    private fun run(root: Path, task: String): BuildResult = runner(root, task).build()

    private fun report(root: Path, task: String): String = root.resolve("build/$task.txt").readText()
}

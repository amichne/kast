package support.architecture

import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.readText
import kotlin.io.path.writeText
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class VerificationGraphTaskTest {
    @TempDir lateinit var directory: Path

    @Test
    fun `isolated consumer keeps the producer and its relocated output`() {
        fixture()
        val module = directory.resolve("kernel/build.gradle")
        module.writeText(module.readText() + """

            layout.buildDirectory = layout.projectDirectory.dir('relocated')
            def message = tasks.register('produceMessage', Copy) {
                from('message.txt')
                into(layout.buildDirectory.dir('message'))
            }
            configurations.consumable('messageElements') {
                outgoing.artifact(message.map { it.destinationDir })
            }
        """.trimIndent())
        directory.resolve("kernel/message.txt").writeText("producer output\n")
        val root = directory.resolve("build.gradle")
        root.writeText(root.readText() + """

            def message = support.ProjectOutputKt.consumeProjectOutput(project, 'messageFiles', ':kernel', 'messageElements')
            tasks.register('consumeMessage', Sync) {
                from(message)
                into(layout.buildDirectory.dir('message'))
            }
        """.trimIndent())
        fun consume() = runner().withArguments("consumeMessage", "--isolated-projects", "--console=plain").build()
        val result = consume()
        assertEquals(TaskOutcome.SUCCESS, result.task(":kernel:produceMessage")?.outcome)
        assertEquals("producer output\n", directory.resolve("build/message/message.txt").readText())
        assertTrue(java.nio.file.Files.exists(directory.resolve("kernel/relocated/message/message.txt")))
        val repeated = consume()
        assertTrue(repeated.output.contains("Reusing configuration cache"), repeated.output)
        assertEquals(TaskOutcome.UP_TO_DATE, repeated.task(":consumeMessage")?.outcome)
    }

    @Test
    fun `help avoids module facts and unrelated task realization`() {
        fixture()
        val module = directory.resolve("symbol/contract/build.gradle")
        module.writeText(module.readText() + "\ntasks.register('unrelated') { throw new GradleException('eager task') }\n")
        val result = runner().withArguments("help", "--isolated-projects", "--console=plain").build()
        assertFalse(result.tasks.any { it.path.endsWith(":collectModuleBuildFacts") })
        assertFalse(result.tasks.any { it.path.endsWith(":compileJava") })
        assertFalse(java.nio.file.Files.exists(directory.resolve("build/reports/ci/verification-graph.json")))
    }

    @Test
    fun `verification graph keeps test fixture consumers, rejects unrelated consumers, and ignores topology-neutral edits`() {
        fixture()
        val result = runner().build()
        val report = report()
        val consumers = report.getValue("consumers").jsonArray.associate { row ->
            val entry = row.jsonObject
            entry.getValue("owner").jsonPrimitive.content to
                entry.getValue("affected").jsonArray.map { it.jsonPrimitive.content }
        }
        assertEquals(
            listOf(":query:contract", ":source:contract", ":symbol:contract"),
            consumers.getValue(":symbol:contract"),
        )
        assertEquals(listOf(":source:contract"), consumers.getValue(":source:contract"))
        val symbolRoots = report.getValue("consumers").jsonArray.single {
            it.jsonObject.getValue("owner").jsonPrimitive.content == ":symbol:contract"
        }.jsonObject.getValue("sourceRoots").jsonArray.map { it.jsonPrimitive.content }
        assertEquals(
            listOf("main", "test", "testFixtures").flatMap { sourceSet ->
                listOf("java", "resources").map { "symbol/contract/src/$sourceSet/$it" }
            },
            symbolRoots,
        )
        assertEquals("DECLARED_PRODUCTION_TEST_FIXTURE_CONSUMERS", report.getValue("evidence").jsonPrimitive.content)
        assertFalse(result.tasks.any { it.path.endsWith("compileJava") || it.path == ":verifyKastArchitecture" })
        val repeated = runner().build()
        assertTrue(repeated.output.contains("Reusing configuration cache"), repeated.output)
        assertEquals(report, report())
        val build = directory.resolve("build.gradle")
        build.writeText(build.readText() + "\n// authored graph input changed\n")
        runner().build()
        // The graph records topology only: an edit that keeps every dependency needs no regeneration.
        assertEquals(report, report())
        assertFalse(report.containsKey("inputs"))
        assertEquals(2, report.getValue("schemaVersion").jsonPrimitive.content.toInt())
    }

    @Test
    fun `authored roots cannot disappear under the owner's relocated output`() {
        fixture()
        val module = directory.resolve("kernel/build.gradle")
        module.writeText(module.readText() + """
            layout.buildDirectory = layout.projectDirectory.dir('work')
            sourceSets.main.java.srcDir 'work/handwritten'
        """.trimIndent())
        val result = runner().buildAndFail()
        assertTrue(result.output.contains("Authored source kernel/work/handwritten overlaps output kernel/work"), result.output)
    }

    @Test
    fun `authored root cannot hide under a sibling output`() {
        fixture()
        val consumer = directory.resolve("symbol/contract/build.gradle")
        consumer.writeText(consumer.readText() + "\nsourceSets.test.java.srcDir '../../kernel/build/shared'")
        val result = runner().buildAndFail()
        assertTrue(result.output.contains("Authored source kernel/build/shared overlaps output kernel/build"), result.output)
    }

    @Test
    fun `authored root cannot hide under relocated root output`() {
        fixture()
        val build = directory.resolve("build.gradle")
        build.writeText(build.readText() + "\nlayout.buildDirectory = layout.projectDirectory.dir('out')")
        val module = directory.resolve("kernel/build.gradle")
        module.writeText(module.readText() + "\nsourceSets.testFixtures.java.srcDir '../out/fixtures'")
        val result = runner().buildAndFail()
        assertTrue(result.output.contains("Authored source out/fixtures overlaps output out"), result.output)
    }

    @Test
    fun `a declared generator supplies its source set without becoming an authored input`() {
        fixture()
        val module = directory.resolve("kernel/build.gradle")
        directory.resolve("kernel/Generated.java").writeText("public class Generated {}\n")
        module.writeText(module.readText() + """
            def sources = layout.buildDirectory.dir('generated/api')
            def emit = tasks.register('emit', Copy) {
                from 'Generated.java'
                into sources
            }
            sourceSets.main.java.srcDir(kastGeneratedSources.from(sources, emit))
        """.trimIndent())
        val result = runner().withArguments(
            "generateVerificationGraph", ":kernel:compileJava", "--isolated-projects", "--console=plain",
        ).build()
        assertEquals(TaskOutcome.SUCCESS, result.task(":kernel:emit")?.outcome)
        assertTrue(java.nio.file.Files.isRegularFile(directory.resolve("kernel/build/classes/java/main/Generated.class")))
        assertFalse(report().toString().contains("generated/api"))
    }

    @Test
    fun `an unrelated producer cannot authorize a directory of sources`() {
        fixture()
        val module = directory.resolve("kernel/build.gradle")
        module.writeText(module.readText() + """
            def sources = layout.buildDirectory.dir('handwritten')
            def unrelated = tasks.register('unrelated', Copy) {
                into layout.buildDirectory.dir('generated/something-else')
            }
            sourceSets.main.java.srcDir(kastGeneratedSources.from(sources, unrelated))
        """.trimIndent())
        val result = runner().buildAndFail()
        assertTrue(result.output.contains("must contain an output of :kernel:unrelated"), result.output)
    }

    @Test
    fun `remapped roots keep fixture consumers and reproduce across checkouts`() {
        val parent = directory
        val reports = listOf("first", "another checkout").map { name ->
            directory = parent.resolve(name).createDirectories()
            fixture()
            val settings = directory.resolve("settings.gradle")
            settings.writeText(settings.readText() + """
                project(':symbol').projectDir = file('engine/symbol')
                project(':symbol:contract').projectDir = file('api/identity')
            """.trimIndent())
            directory.resolve("engine/symbol").createDirectories()
            directory.resolve("api").createDirectories()
            java.nio.file.Files.move(directory.resolve("symbol/contract"), directory.resolve("api/identity"))
            runner().build()
            val owner = report().getValue("consumers").jsonArray.single {
                it.jsonObject.getValue("owner").jsonPrimitive.content == ":symbol:contract"
            }.jsonObject
            assertEquals(
                listOf(":query:contract", ":source:contract", ":symbol:contract"),
                owner.getValue("affected").jsonArray.map { it.jsonPrimitive.content },
            )
            val roots = owner.getValue("sourceRoots").jsonArray.map { it.jsonPrimitive.content }
            assertTrue("api/identity/src/testFixtures/java" in roots)
            assertTrue(roots.all { it.startsWith("api/identity/src/") })
            val reuse = runner().build()
            assertTrue(reuse.output.contains("Reusing configuration cache"), reuse.output)
            directory.resolve("build/reports/ci/verification-graph.json").readText()
        }
        assertEquals(reports.first(), reports.last())
    }

    private fun fixture() {
        directory.resolve("settings.gradle").writeText(
            "rootProject.name = 'verification-graph-fixture'\n" +
                "include ':kernel', ':symbol:contract', ':query:contract', ':source:contract'\n" +
                "gradle.lifecycle.beforeProject { group = 'example'; version = '1' }\n",
        )
        directory.resolve("build.gradle").writeText("plugins { id 'kast.architecture' }\n")
        val scripts = mapOf(
            "kernel" to "",
            "symbol/contract" to "dependencies { api project(':kernel') }",
            "query/contract" to "dependencies { testImplementation testFixtures(project(':symbol:contract')) }",
            "source/contract" to "dependencies { testImplementation project(':query:contract') }",
        )
        scripts.forEach { (path, dependencies) ->
            val module = directory.resolve(path).createDirectories()
            module.resolve("build.gradle").writeText(
                "plugins { id 'java-library'; id 'java-test-fixtures'; id 'kast.module-facts' }\n" + dependencies,
            )
        }
    }

    private fun runner(): GradleRunner = GradleRunner.create()
        .withProjectDir(directory.toFile())
        .withPluginClasspath()
        .withArguments("generateVerificationGraph", "--isolated-projects", "--configuration-cache", "--console=plain", "--no-watch-fs")

    private fun report() = Json.parseToJsonElement(
        directory.resolve("build/reports/ci/verification-graph.json").readText(),
    ).jsonObject
}

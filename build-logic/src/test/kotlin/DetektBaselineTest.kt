import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.deleteExisting
import kotlin.io.path.writeText
import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class DetektBaselineTest {
    @TempDir lateinit var temporaryDirectory: Path

    @Test
    fun `native baseline accepts recorded findings and rejects new findings`() {
        temporaryDirectory.resolve("settings.gradle").writeText("rootProject.name = 'detekt-baseline-fixture'\n")
        temporaryDirectory
            .resolve("build.gradle")
            .writeText(
                """
                plugins { id 'dev.detekt' }
                repositories {
                    maven { url = uri('https://maven-central.storage-download.googleapis.com/maven2/') }
                    mavenCentral()
                }
                detekt {
                    toolVersion = '2.0.0-alpha.6'
                    baseline.set(layout.projectDirectory.file('baseline.xml'))
                }
                """
                    .trimIndent()
            )
        val source = temporaryDirectory.resolve("src/main/kotlin/example/Example.kt")
        source.parent.createDirectories()
        source.writeText("package example\nfun existing(value: Int): Int = value + 42\n")
        val runner = GradleRunner.create().withProjectDir(temporaryDirectory.toFile()).withPluginClasspath()

        val original = runner.withArguments("detekt", "--console=plain", "--no-watch-fs").buildAndFail()
        assertTrue(original.output.contains("MagicNumber"), original.output)
        runner.withArguments("detektBaseline", "--console=plain", "--no-watch-fs").build()
        runner.withArguments("detekt", "--console=plain", "--no-watch-fs").build()

        source.writeText(
            "package example\nfun existing(value: Int): Int = value + 42\nfun added(value: Int): Int = value + 43\n"
        )
        val added = runner.withArguments("detekt", "--console=plain", "--no-watch-fs").buildAndFail()
        assertTrue(added.output.contains("MagicNumber"), added.output)
        assertTrue(added.output.contains("Example.kt:3:"), added.output)
    }

    @Test
    fun `check rejects a violation that only type resolution can find`() {
        temporaryDirectory.resolve("settings.gradle").writeText("rootProject.name = 'typed-detekt-fixture'\n")
        temporaryDirectory
            .resolve("build.gradle")
            .writeText(
                """
                plugins {
                    id 'org.jetbrains.kotlin.jvm'
                    id 'kast.kotlin-quality'
                }
                repositories {
                    maven { url = uri('https://maven-central.storage-download.googleapis.com/maven2/') }
                    mavenCentral()
                }
                """
                    .trimIndent()
            )
        val config = temporaryDirectory.resolve("config/detekt/detekt.yml")
        config.parent.createDirectories()
        config.writeText("complexity:\n  NamedArguments:\n    active: true\n    allowedArguments: 3\n")
        val runner = GradleRunner.create().withProjectDir(temporaryDirectory.toFile()).withPluginClasspath()
        val arguments = listOf("detekt", "--continue", "--console=plain", "--no-watch-fs")

        fun writeCalls(call: String) =
            listOf("main" to "Main", "test" to "Test").forEach { (sourceSet, name) ->
                val source = temporaryDirectory.resolve("src/$sourceSet/kotlin/example/$name.kt")
                source.parent.createDirectories()
                source.writeText("package example\n\nval joined$name = $call\n")
            }

        writeCalls("maxOf(a = 1, b = 2, c = 3)")
        runner.withArguments(arguments).build()

        writeCalls("\"text\".regionMatches(0, \"text\", 0, 2)")
        val rejected = runner.withArguments(arguments).buildAndFail()
        assertTrue(rejected.output.contains("Main.kt:3:"), rejected.output)
        assertTrue(rejected.output.contains("Test.kt:3:"), rejected.output)
        assertTrue(rejected.output.contains("NamedArguments"), rejected.output)
    }

    @Test
    fun `check rejects a recorded finding that the code no longer has`() {
        temporaryDirectory.resolve("settings.gradle").writeText("rootProject.name = 'stale-finding-fixture'\n")
        temporaryDirectory
            .resolve("build.gradle")
            .writeText(
                """
                plugins {
                    id 'org.jetbrains.kotlin.jvm'
                    id 'kast.kotlin-quality'
                }
                repositories {
                    maven { url = uri('https://maven-central.storage-download.googleapis.com/maven2/') }
                    mavenCentral()
                }
                """
                    .trimIndent()
            )
        val config = temporaryDirectory.resolve("config/detekt/detekt.yml")
        config.parent.createDirectories()
        config.writeText("style:\n  MagicNumber:\n    active: true\n")
        val source = temporaryDirectory.resolve("src/main/kotlin/example/Main.kt")
        source.parent.createDirectories()
        val recorded = temporaryDirectory.resolve("config/detekt/baselines/baseline-main.xml")
        recorded.parent.createDirectories()
        val finding = "MagicNumber:Main.kt:42"
        fun record(permanent: String = "", current: String = "") =
            recorded.writeText(
                "<SmellBaseline><ManuallySuppressedIssues>$permanent</ManuallySuppressedIssues>" +
                    "<CurrentIssues>$current</CurrentIssues></SmellBaseline>\n"
            )
        val runner =
            GradleRunner.create()
                .withProjectDir(temporaryDirectory.toFile())
                .withPluginClasspath()
                .withArguments("detekt", "--continue", "--console=plain", "--no-watch-fs")

        source.writeText("package example\n\nfun answer(value: Int): Int = value + 42\n")
        record(current = "<ID>$finding</ID>")
        runner.build()

        record(permanent = "<ID>$finding</ID>")
        val permanent = runner.buildAndFail()
        assertTrue(permanent.output.contains("PERMANENT_SUPPRESSION $finding"), permanent.output)

        record(current = "<ID>$finding</ID>")
        source.writeText("package example\n\nfun answer(value: Int): Int = value\n")
        val repaired = runner.buildAndFail()
        assertTrue(repaired.output.contains("STALE_FINDING $finding"), repaired.output)

        source.deleteExisting()
        val unread = runner.buildAndFail()
        assertTrue(unread.output.contains("STALE_FINDING $finding"), unread.output)
    }

    @Test
    fun `compiler rejects unreachable code, ignored results and unchecked casts`() {
        temporaryDirectory.resolve("settings.gradle").writeText("rootProject.name = 'compiler-rules-fixture'\n")
        temporaryDirectory
            .resolve("build.gradle")
            .writeText(
                """
                plugins {
                    id 'org.jetbrains.kotlin.jvm'
                    id 'kast.kotlin-quality'
                }
                repositories {
                    maven { url = uri('https://maven-central.storage-download.googleapis.com/maven2/') }
                    mavenCentral()
                }
                """
                    .trimIndent()
            )
        val source = temporaryDirectory.resolve("src/main/kotlin/example/Main.kt")
        source.parent.createDirectories()
        val runner = GradleRunner.create().withProjectDir(temporaryDirectory.toFile()).withPluginClasspath()
        val arguments = listOf("compileKotlin", "--console=plain", "--no-watch-fs")

        source.writeText(
            """
            package example

            fun answer(text: String): Int {
                println()
                val _ = parse(text)
                return parse(text)
            }

            private fun parse(text: String): Int = text.length
            """
                .trimIndent()
        )
        runner.withArguments(arguments).build()

        val rejected =
            listOf(
                "fun f(): Int {\n    return 1\n    println()\n}" to "Unreachable code",
                "fun f(text: String) {\n    parse(text)\n}" to "Unused return value of 'parse'",
                "fun f(text: String) {\n    val length = parse(text)\n}" to "Variable is unused",
                "fun f(value: Any): List<String> = value as List<String>" to "Unchecked cast",
            )
        rejected.forEach { (declaration, reason) ->
            source.writeText("package example\n\n$declaration\n\nfun parse(text: String): Int = text.length\n")
            val result = runner.withArguments(arguments).buildAndFail()
            assertTrue(result.output.contains(reason), "$reason\n${result.output}")
        }
    }

    @Test
    fun `quality check schedules the typed detekt analysis of every compilation`() {
        temporaryDirectory.resolve("settings.gradle").writeText("rootProject.name = 'detekt-check-fixture'\n")
        temporaryDirectory
            .resolve("build.gradle")
            .writeText(
                """
                plugins {
                    id 'org.jetbrains.kotlin.jvm'
                    id 'kast.kotlin-quality'
                }
                repositories { mavenCentral() }
                sourceSets { laterAddition }
                """
                    .trimIndent()
            )

        val result =
            GradleRunner.create()
                .withProjectDir(temporaryDirectory.toFile())
                .withPluginClasspath()
                .withArguments("check", "--dry-run", "--console=plain")
                .build()
        val detektTasks =
            result.output.lineSequence().filter { it.matches(Regex("^:detekt[A-Za-z]* SKIPPED$")) }.toSet()

        assertEquals(
            setOf(":detekt", ":detektMain", ":detektTest", ":detektLaterAddition").map { "$it SKIPPED" }.toSet(),
            detektTasks,
            result.output,
        )
    }

    @Test
    fun `scoped check includes module quality and tests without product assembly`() {
        temporaryDirectory.resolve("settings.gradle").writeText("rootProject.name = 'scoped-check-fixture'\n")
        temporaryDirectory.resolve("build.gradle").writeText(
            """
            plugins {
                id 'org.jetbrains.kotlin.jvm'
                id 'kast.kotlin-quality'
            }
            tasks.register('assembleRelease') { throw new GradleException('product assembly entered the edit loop') }
            """.trimIndent(),
        )
        val result = GradleRunner.create()
            .withProjectDir(temporaryDirectory.toFile())
            .withPluginClasspath()
            .withArguments("scopedCheck", "--dry-run", "--console=plain")
            .build()
        val scheduled = result.output.lineSequence().filter { it.endsWith(" SKIPPED") }.toSet()
        listOf("spotlessCheck", "checkMainKotlinFileLength", "checkTestKotlinFileLength", "detekt", "test")
            .forEach { task -> assertTrue(":$task SKIPPED" in scheduled, result.output) }
        assertTrue(":assembleRelease SKIPPED" !in scheduled, result.output)
    }
}

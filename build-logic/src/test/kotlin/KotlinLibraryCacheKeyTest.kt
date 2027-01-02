import java.nio.file.Path
import kotlin.io.path.createDirectories
import kotlin.io.path.writeText
import org.gradle.testkit.runner.GradleRunner
import org.gradle.testkit.runner.TaskOutcome
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class KotlinLibraryCacheKeyTest {
    @TempDir lateinit var root: Path

    /**
     * The version of a checkout comes from `git describe`, so each commit has another one. A baseline holds the
     * compiled tests of one commit, and a later commit can use them only when its cache keys are the same.
     */
    @Test
    fun `another project version keeps the cache keys of each compilation`() {
        val catalog = System.getProperty("kast.versionCatalog").replace("\\", "/")
        root.resolve("settings.gradle").writeText(
            """
            rootProject.name = 'cache-key-fixture'
            dependencyResolutionManagement {
                repositories {
                    maven { url = uri('https://maven-central.storage-download.googleapis.com/maven2/') }
                    mavenCentral()
                }
                versionCatalogs { libs { from(files('$catalog')) } }
            }
            buildCache { local { directory = file('build-cache') } }
            """.trimIndent(),
        )
        root.resolve("build.gradle").writeText("plugins { id 'kast.kotlin-library'; id 'java-test-fixtures' }\n")
        source("main", "Answer", "internal fun answer(): Int = 42")
        source("testFixtures", "Fixture", "fun fixture(): Int = 1")
        // A test reads an internal declaration only through the friend paths of its compilation.
        source("test", "AnswerTest", "fun sum(): Int = answer() + fixture()")
        val compilations = listOf(":compileKotlin", ":compileTestFixturesKotlin", ":compileTestKotlin")

        val first = compile(compilations, version = "1.2.0-37-g430a355c6")
        assertEquals(List(compilations.size) { TaskOutcome.SUCCESS }, compilations.map { first.task(it)?.outcome })
        root.resolve("build").toFile().deleteRecursively()
        val second = compile(compilations, version = "1.2.0-41-g2f6a03784")

        assertEquals(
            List(compilations.size) { TaskOutcome.FROM_CACHE },
            compilations.map { second.task(it)?.outcome },
            second.output,
        )
    }

    private fun source(sourceSet: String, name: String, declaration: String) {
        val file = root.resolve("src/$sourceSet/kotlin/example/$name.kt")
        file.parent.createDirectories()
        file.writeText("package example\n\n$declaration\n")
    }

    private fun compile(tasks: List<String>, version: String) =
        GradleRunner.create()
            .withProjectDir(root.toFile())
            .withPluginClasspath()
            .withArguments(tasks + listOf("-Pversion=$version", "--build-cache", "--console=plain", "--no-watch-fs"))
            .build()
}

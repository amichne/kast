package io.github.amichne.kast.runtime.hosted.workspace

import com.intellij.util.execution.ParametersListUtil
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** Runs the init script in a build of the Gradle version that builds Kast. */
class BuildReadScriptTest {
    @TempDir lateinit var directory: Path

    private val build: Path by lazy { Files.createDirectory(directory.toRealPath().resolve("build of a user")) }

    private fun write(file: String, text: String) {
        val path = build.resolve(file)
        Files.createDirectories(path.parent)
        Files.writeString(path, text)
    }

    @Test
    fun `the script names what each kind of access reads, in the root build and in buildSrc`() {
        for (file in TEXTS) write(file, "text")
        write("modules/app/marker.txt", "")
        write("settings.gradle", "rootDir.toPath().resolve('settings.txt').text")
        write("buildSrc/build.gradle", "file('logic.txt').text")
        write("build.gradle", SCRIPT)
        val observer = BuildReadObserver.start(directory.resolve("reads of a user"))
        run(ParametersListUtil.parse(observer.arguments.joinToString(" ")))
        val observed = observer.finish() as ObservedReads.Observed
        assertEquals(TEXTS, TEXTS.filter { build.resolve(it).toString() in observed.contents })
        assertEquals(PlaceKind.ABSENT, observed.entries[build.resolve("absent.txt").toString()], "$observed")
        assertEquals(PlaceKind.CHANGED, observed.entries[build.resolve("late.txt").toString()], "$observed")
        assertEquals(
            listOf(ObservedListing.Names(setOf("app")), ObservedListing.Absent),
            listOf("modules", "no-modules").map { observed.listings[build.resolve(it).toString()] },
        )
        assertFalse(build.resolve("modules/app/marker.txt").toString() in observed.contents)
        assertEquals(ObservedReads.Unobserved(UnobservedCause.NO_RESULT), observer.finish())
    }

    @Test
    fun `a Gradle version without the listener gives no record`() {
        write("settings.gradle", "")
        val script = Files.readString(Path.of(checkNotNull(javaClass.getResource(RESOURCE)).toURI()))
        val own = Files.createDirectory(directory.toRealPath().resolve("own"))
        val other = script.replace("org.gradle.internal.", "org.gradle.internal.absent.")
        val written = Files.writeString(own.resolve(BuildReadDirectory.SCRIPT), other)
        run(listOf("--init-script", written.toString()))
        val result = Files.newDirectoryStream(own, "*.json").use { it.single() }
        assertEquals(
            ObservedReads.Unobserved(UnobservedCause.NO_GRADLE_LISTENER),
            BuildReadObserver.read(Files.readString(result)),
        )
    }

    @Test
    fun `a result of another shape gives no record`() {
        val result = Json.encodeToString<BuildReads>(BuildReads.NONE)
        assertEquals(ObservedReads.Unobserved(UnobservedCause.DAMAGED), BuildReadObserver.read(result))
    }

    private fun run(arguments: List<String>) {
        val java = Path.of(System.getProperty("java.home"), "bin", "java").toString()
        val home = Path.of(System.getProperty("kast.test.gradle.home"))
        val launcher = Files.newDirectoryStream(home.resolve("lib"), "gradle-gradle-cli-main-*.jar").use { it.single() }
        val output = directory.resolve("output.txt")
        val process =
            ProcessBuilder(listOf(java, "-jar", launcher.toString()) + GRADLE + arguments)
                .directory(build.toFile())
                .redirectErrorStream(true)
                .redirectOutput(output.toFile())
                .apply { environment()["GRADLE_USER_HOME"] = directory.resolve("home").toString() }
                .start()
        val ended = process.waitFor(2, TimeUnit.MINUTES)
        if (!ended) process.destroyForcibly()
        assertTrue(ended && process.exitValue() == 0) { Files.readString(output) }
    }

    private companion object {
        const val RESOURCE = "/kast-gradle/${BuildReadDirectory.SCRIPT}"
        val GRADLE = listOf("--no-daemon", "--offline", "--quiet", "help")
        val TEXTS =
            listOf(
                "settings.txt",
                "buildSrc/logic.txt",
                "text.txt",
                "stream.txt",
                "provider.txt",
                "random.txt",
                "s.txt",
            )
        val SCRIPT =
            """
            file('text.txt').text
            file('stream.txt').withInputStream { it.read() }
            providers.fileContents(layout.projectDirectory.file('provider.txt')).asText.get()
            new RandomAccessFile(file('random.txt'), 'r').withCloseable { it.read() }
            new Scanner(file('s.txt')).withCloseable { it.next() }
            file('absent.txt').exists()
            file('modules').listFiles()
            file('no-modules').listFiles()
            file('late.txt').exists()
            file('late.txt').text = ''
            file('late.txt').exists()
            """
                .trimIndent()
    }
}

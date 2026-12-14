package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.appserver.query.PublicToolContract
import io.github.amichne.kast.cli.mcp.McpInitializeResult
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

/** The installed Control executable's private entries, without adjacent launchers or an installed Host. */
@Tag("public-launcher")
class NativeControlCompositionTest {
    @Test
    fun `one native executable serves query metadata and service rejection`(@TempDir directory: Path) =
        NativePublicFixture(directory).use { fixture ->
            val executable = fixture.payload
            val query = run(executable, fixture.home, "query", "describe")
            assertEquals(0, query.first, query.second)
            assertEquals(
                "kast.cli.describe.v1",
                Json.parseToJsonElement(query.second).jsonObject.getValue("schema").jsonPrimitive.content,
            )
            assertEquals(64, run(executable, fixture.home, "service", "unknown").first)
        }

    @Test
    fun `unknown native entry rejects before command dispatch`(@TempDir directory: Path) =
        NativePublicFixture(directory).use { fixture ->
            assertEquals(2, run(fixture.payload, fixture.home, "unknown", "describe").first)
        }

    @Test
    fun `bare help matches the management parser even with no runtime receipt`(@TempDir directory: Path) =
        NativePublicFixture(directory).use { fixture ->
            val expected = run(fixture.payload, fixture.home, "management", "--help")
            assertEquals(0, expected.first, expected.second)
            Files.delete(fixture.installation.parent.resolve("management.json"))
            for (flag in listOf("--help", "-h")) {
                val process = fixture.start("help", listOf(flag))
                assertTrue(process.waitFor(10, TimeUnit.SECONDS))
                assertEquals(0, process.exitValue())
                assertEquals(expected.second, Files.readString(directory.resolve("help.stdout")))
                assertEquals("", Files.readString(directory.resolve("help.stderr")))
            }
        }

    @Test
    fun `archive training loads planning and MCP without a workspace`(@TempDir directory: Path) =
        NativePublicFixture(directory).use { fixture ->
            val help = run(fixture.payload, fixture.home, "management", "--help")
            assertEquals(0, help.first, help.second)
            val list = directory.resolve("loaded-classes")
            val options = listOf("-XX:DumpLoadedClassList=$list")
            assertEquals(help, run(fixture.payload, fixture.home, "archive-training", options = options))
            val loaded = Files.readAllLines(list).map { it.substringBefore(' ') }.toSet()
            for (type in listOf(PublicToolContract::class.java, McpInitializeResult::class.java)) {
                assertTrue(type.name.replace('.', '/') in loaded, "Archive training missed ${type.name}")
            }
            assertEquals(2, run(fixture.payload, fixture.home, "archive-training", "query").first)
        }

    private fun run(
        executable: Path,
        directory: Path,
        entry: String,
        vararg arguments: String,
        options: List<String> = emptyList(),
    ): Pair<Int, String> {
        val output = directory.resolve("$entry.stdout")
        val child =
            ProcessBuilder(listOf(executable.toString()) + options + "--internal-entrypoint=$entry" + arguments)
                .directory(directory.toFile())
                .redirectOutput(output.toFile())
                .redirectError(directory.resolve("$entry.stderr").toFile())
                .apply {
                    environment().clear()
                    environment()["HOME"] = directory.toString()
                    environment()["PATH"] = "/usr/bin:/bin"
                }
                .start()
        child.outputStream.close()
        try {
            assertTrue(child.waitFor(20, TimeUnit.SECONDS), "Native entry did not settle")
            return child.exitValue() to Files.readString(output)
        } finally {
            if (child.isAlive) child.destroyForcibly()
        }
    }
}

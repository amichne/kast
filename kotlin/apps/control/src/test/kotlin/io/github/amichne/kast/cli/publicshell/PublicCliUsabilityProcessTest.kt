package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

@Serializable private data class MixedRun(val type: String, val request: JsonObject)

class PublicCliUsabilityProcessTest {
    @TempDir lateinit var temporary: Path

    private val children
        get() = PublicCliProcessFixture(temporary)

    @Test
    fun `bare RUN file and stdin produce the wrapped plan and preserve schema rejection`() {
        val examples = PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS).examples
        val example = examples.getValue("boundedCallerWalk").value
        val action = example.jsonObject.getValue("request").toString()
        val stdin = listOf("query", "plan", "--request", "-")
        val expected = children.child(stdin, example.toString().encodeToByteArray())
        assertEquals(0, expected.first)
        assertEquals(expected, children.child(stdin, action.encodeToByteArray()))
        val file = Files.writeString(temporary.resolve("walk.json"), action)
        assertEquals(expected, children.child(listOf("query", "plan", "--request", file.toString())))
        for (invalid in
            listOf(
                Json.encodeToString(MixedRun("RUN", example.jsonObject.getValue("request").jsonObject)),
                action.replace("execution_budget", "unknownBudget"),
                examples.getValue("resumeQuery").value.jsonObject.getValue("request").toString(),
            )) {
            assertEquals(2, children.child(stdin, invalid.encodeToByteArray()).first)
        }
    }

    @Test
    fun `schema discovery pipes bounded JSON without preparing a workspace`() {
        val args =
            listOf(
                "describe",
                "query",
                "--section",
                "input",
                "--pointer",
                "",
                "--json",
                "--max-results",
                "1",
                "--max-returned-bytes",
                "1024",
            )
        var stderr = ""
        val first = children.child(args, diagnostics = { stderr = it })
        assertEquals(0, first.first)
        assertEquals("", stderr)
        assertTrue(first.second.toByteArray(Charsets.UTF_8).size <= 1024)
        val content = Json.parseToJsonElement(first.second).jsonObject.getValue("content").jsonObject
        assertEquals("PAGE", content.getValue("type").jsonPrimitive.content)
        assertEquals("false", content.getValue("complete").jsonPrimitive.content)
        assertEquals(
            0,
            children.child(args + listOf("--cursor", content.getValue("next_cursor").jsonPrimitive.content)).first,
        )
        val missing =
            children.child(listOf("describe", "query", "--section", "input", "--pointer", "/absent", "--json"))
        assertEquals(2, missing.first)
        assertTrue(missing.second.contains("POINTER_NOT_FOUND"))
    }

    @Test
    fun `stdin request and file request produce the same JSON plan`() {
        val input =
            PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS)
                .examples
                .getValue("runByName")
                .value
                .toString()
        val file = temporary.resolve("request.json")
        Files.writeString(file, input)
        val fromFile = children.child(listOf("query", "plan", "--request", file.toString(), "--json"))
        val fromPipe = children.child(listOf("query", "plan", "--request", "-", "--json"), bytes = input.toByteArray())
        assertEquals(0, fromPipe.first)
        assertEquals(fromFile, fromPipe)
        assertEquals(
            "PLANNED",
            Json.parseToJsonElement(fromPipe.second).jsonObject.getValue("type").jsonPrimitive.content,
        )
    }

    @Test
    fun `namespace help exposes read commands without host effects`() {
        for ((namespace, commands) in
            listOf("source" to listOf("source read"), "result" to listOf("result read", "result resume"))) {
            val result = children.child(listOf(namespace, "--help"))
            assertEquals(0, result.first)
            for (command in commands) {
                assertTrue(result.second.contains("kast $command"), result.second)
                assertTrue(
                    result.second.contains(
                        "kast describe ${command.replace(' ', '.')} --section input --pointer '' --json"
                    ),
                    result.second,
                )
            }
        }
        assertEquals(2, children.child(listOf("source", "unknown", "--help")).first)
        assertEquals(2, children.child(listOf("result")).first)
    }

    @Test
    fun `json flag keeps the default JSON for plans and descriptors and selects the input failure document`() {
        for (args in
            listOf(
                listOf("query", "plan", "--name", "OrderService"),
                listOf("describe", "query"),
            )) {
            assertEquals(children.child(args), children.child(args + "--json"))
        }
        val invalid = listOf("query", "--name", "OrderService", "--fields", "name,name")
        assertEquals(2 to "", children.child(invalid))
        val selected = children.child(invalid + "--json")
        assertEquals(2, selected.first)
        assertTrue(selected.second.contains("INVALID_COMMAND"), selected.second)
    }

    @Test
    fun `request path errors explain file and stdin modes without exposing the input`() {
        var diagnostic = ""
        val inline =
            PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS)
                .examples
                .getValue("runByName")
                .value
                .toString()
        val rejected = children.child(listOf("query", "plan", "--request", inline), diagnostics = { diagnostic = it })
        assertEquals(5, rejected.first)
        assertTrue(diagnostic.contains("--request FILE"), diagnostic)
        assertTrue(diagnostic.contains("--request -"), diagnostic)
        assertFalse(diagnostic.contains(inline), diagnostic)
        assertFalse(diagnostic.contains("Order"), diagnostic)
        val missing =
            children.child(
                listOf("query", "plan", "--request", temporary.resolve("absent.json").toString()),
                diagnostics = { diagnostic = it },
            )
        assertEquals(5, missing.first)
        assertTrue(diagnostic.contains("--request FILE"), diagnostic)
    }

    @Test
    fun `field rejection explains accepted values and incompatible output`() {
        var diagnostic = ""
        val invalid =
            children.child(
                listOf("query", "plan", "--name", "OrderService", "--fields", "name,name"),
                diagnostics = { diagnostic = it },
            )
        assertEquals(2, invalid.first)
        assertTrue(diagnostic.contains("name,location,signature,source"), diagnostic)
        val incompatible =
            children.child(
                listOf("query", "plan", "--name", "OrderService", "--fields", "name", "--output", "occurrences"),
                diagnostics = { diagnostic = it },
            )
        assertEquals(2, incompatible.first)
        assertTrue(diagnostic.contains("--output symbols"), diagnostic)
        assertEquals(
            0,
            children.child(listOf("query", "plan", "--name", "OrderService", "--fields", "name,signature")).first,
        )
    }
}

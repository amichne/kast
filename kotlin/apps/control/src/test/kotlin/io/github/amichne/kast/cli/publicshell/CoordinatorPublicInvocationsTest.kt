package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.coordinator.AdmittedPublicInvocation
import io.github.amichne.kast.coordinator.PublicInvocationInput
import io.github.amichne.kast.coordinator.PublicInvocationProtocol
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class CoordinatorPublicInvocationsTest {
    @Test
    fun `a relative request file resolves against the caller's directory, not the coordinator's`(
        @TempDir caller: Path
    ) {
        // The coordinator's own working directory never holds the caller's file.
        assertNotEquals(Path.of("").toAbsolutePath(), caller)
        val planned = preparedPlanRequest()
        Files.writeString(caller.resolve("request.json"), planned)
        val outcome =
            CoordinatorPublicInvocations(caller.resolve("unused-product"))
                .invoke(
                    invocation(caller, listOf("query", "plan", "--request", "request.json", "--json")),
                    { _, _ -> error("request planning reaches no semantic client") },
                    noInput,
                )
        assertEquals(PublicShellExit.COMPLETE.code, outcome.exitCode, outcome.output)
        assertEquals(
            "PLANNED",
            Json.parseToJsonElement(outcome.output).jsonObject.getValue("type").jsonPrimitive.content,
        )
    }

    @Test
    fun `hook namespaces are refused because they read the coordinator's own process state`(@TempDir caller: Path) {
        for (namespace in listOf("hook", "workspace")) {
            val refuse = { arguments: List<String> ->
                CoordinatorPublicInvocations(caller)
                    .invoke(
                        invocation(caller, arguments),
                        { _, _ -> error("a refused hook reaches no semantic client") },
                        { error("a refused hook reads no input") },
                    )
            }
            // Without --json the refusal is stderr guidance only.
            val plain = refuse(listOf(namespace, "session-start"))
            assertEquals(PublicShellExit.INPUT.code to "", plain.exitCode to plain.output)
            assertTrue(plain.diagnostics.single().contains("not served by the coordinator"))
            val outcome = refuse(listOf(namespace, "session-start", "--json"))
            assertEquals(PublicShellExit.INPUT.code, outcome.exitCode)
            assertEquals(
                "REJECTED",
                Json.parseToJsonElement(outcome.output).jsonObject.getValue("type").jsonPrimitive.content,
            )
            assertTrue(outcome.diagnostics.single().contains("not served by the coordinator"))
        }
    }

    @Test
    fun `a private report opens the caller's installed session, and its public spelling is a usage error`(
        @TempDir caller: Path
    ) {
        val failure = { command: List<String> ->
            val arguments = command + listOf("--ref", "exact:v5:A", "--json")
            val reply = CoordinatorPublicInvocations(caller).invoke(invocation(caller, arguments), unused, noInput)
            Json.parseToJsonElement(reply.output).jsonObject.getValue("failure").jsonPrimitive.content
        }
        // No installation exists here, so an admitted report stops at the session and not at the parser.
        assertEquals("CATALOG_UNAVAILABLE", failure(listOf("report", "sites")))
        assertEquals("INVALID_COMMAND", failure(listOf("query", "sites")))
    }

    @Test
    fun `stdin is read only when the admitted command selects it`(@TempDir caller: Path) {
        var reads = 0
        val input = PublicInvocationInput { maximum ->
            reads++
            assertTrue(maximum > 0)
            preparedPlanRequest().toByteArray()
        }
        val products = CoordinatorPublicInvocations(caller)
        val flags =
            products.invoke(
                invocation(caller, listOf("query", "plan", "--name", "StringFeed", "--json")),
                unused,
                input,
            )
        assertEquals(PublicShellExit.COMPLETE.code, flags.exitCode)
        assertEquals(0, reads)
        val stdin =
            products.invoke(invocation(caller, listOf("query", "plan", "--request", "-", "--json")), unused, input)
        assertEquals(PublicShellExit.COMPLETE.code, stdin.exitCode, stdin.output)
        assertEquals(1, reads)
    }

    @Test
    fun `frontend catalog declares the served protocol, the published statuses and only help vectors`() {
        val catalog = PublicFrontendCatalog.document(listOf("lib/kast-cli.jar"))
        assertEquals(PublicInvocationProtocol.version, catalog.invocationProtocol)
        assertEquals(PublicShellExit.entries.associate { it.name to it.code }, catalog.exits)
        assertEquals(9, catalog.exits.getValue("BOOTSTRAP"))
        assertEquals(6, catalog.exits.getValue("PROTOCOL"))
        assertTrue(!Path.of(catalog.socket).isAbsolute)
        assertTrue(catalog.help.isNotEmpty())
        for (entry in catalog.help) {
            val parsed =
                (parsePublicCliArguments(entry.arguments) as io.github.amichne.kast.kernel.Refinement.Refined).value
            assertTrue(
                parsed is PublicCliCommand.Help || parsed is PublicCliCommand.NamespaceHelp,
                entry.arguments.toString(),
            )
        }
        assertTrue(catalog.help.none { it.arguments.first() in setOf("hook", "workspace") })
        assertEquals(Milliseconds(10_000), catalog.handshakeMilliseconds)
        assertEquals("lib/control.jsa", catalog.control.sharedArchive)
        assertEquals(setOf("--help", "-h"), catalog.control.rootHelp.keys)
        assertEquals(catalog.control.rootHelp.getValue("--help"), catalog.control.rootHelp.getValue("-h"))
        // Staging can use only a fixed workload that accepts no user input.
        assertEquals(listOf("--internal-entrypoint=archive-training"), catalog.control.archiveTraining)
    }

    /** The authored schema's first query example, as the public shell's own describe command serves it. */
    private fun preparedPlanRequest(): String {
        val reply =
            CoordinatorPublicInvocations(Path.of("/"))
                .invoke(
                    invocation(Path.of("/"), listOf("describe", "query", "--section", "examples", "--json")),
                    unused,
                    noInput,
                )
        val example = Json.parseToJsonElement(reply.output).jsonObject.getValue("content").jsonArray.first()
        return example.jsonObject.getValue("value").jsonObject.getValue("request").toString()
    }

    private fun invocation(directory: Path, arguments: List<String>, environment: Map<String, String> = emptyMap()) =
        checkNotNull(AdmittedPublicInvocation.admit(directory, arguments, environment))

    private val unused: (Path, Map<String, String>) -> io.github.amichne.kast.coordinator.DaemonOperationClient =
        { _, _ ->
            error("request planning reaches no semantic client")
        }

    private val noInput = PublicInvocationInput { error("no stdin expected") }
}

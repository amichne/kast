package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.coordinator.query.PublicToolContract
import io.github.amichne.kast.distribution.contract.INSTALLATION_SHUTDOWN_FENCE
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Tag
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.CleanupMode
import org.junit.jupiter.api.io.TempDir

/** Actual native public route and Unix peers; these peers do not establish compiler semantics. */
@Tag("public-launcher")
class PublicLauncherCompositionTest {
    @TempDir(cleanup = CleanupMode.ON_SUCCESS) lateinit var temporary: Path

    @Test
    fun `native session hooks preserve the host envelope without project effects`() {
        NativePublicFixture(temporary).use { fixture ->
            val directory = Files.createDirectory(temporary.resolve("non project with spaces"))
            val hook = listOf("--internal-entrypoint=query", "hook", "session-start")
            val child = fixture.start("hook", hook + listOf("--workspace", directory.toString()))
            fixture.assertExit(child, 0, "hook")
            val output = Files.readString(temporary.resolve("hook.stdout"))
            val document = oneDocument(output)
            assertEquals(setOf("additionalContext"), document.keys)
            assertTrue(document.getValue("additionalContext").jsonPrimitive.content.contains("skipped"))
            assertEquals("", Files.readString(temporary.resolve("hook.stderr")))

            val event = Json.encodeToString(mapOf("cwd" to directory.toString()))
            val piped = fixture.start("hook-stdin", hook)
            piped.outputStream.use { it.write(event.encodeToByteArray()) }
            fixture.assertExit(piped, 0, "hook-stdin")
            assertEquals(output, Files.readString(temporary.resolve("hook-stdin.stdout")))
            assertEquals("", Files.readString(temporary.resolve("hook-stdin.stderr")))
        }
    }

    @Test
    fun `actual native executables preserve result data and exit status`() {
        NativePublicFixture(temporary).use { fixture ->
            for ((index, case) in
                listOf(
                        listOf("query", "plan", "--name", "OrderService") to 0,
                        listOf("describe", "query", "--section", "input") to 0,
                        listOf("query", "--name", "OrderService", "--unknown") to 2,
                        listOf("status", "--json") to 0,
                    )
                    .withIndex()) {
                val (arguments, exit) = case
                val standard = fixture.start("json-$index", arguments)
                fixture.assertExit(standard, exit, "json-$index")
                if (usageRejection(arguments)) {
                    assertUsageRejectionDocument(fixture, index, arguments, exit)
                    continue
                }
                val _ = Json.parseToJsonElement(Files.readString(temporary.resolve("json-$index.stdout")))
                if (arguments.first() in setOf("query", "describe")) {
                    assertExplicitJson(fixture, index, arguments, exit)
                }
            }
        }
    }

    @Test
    fun `native metadata help plans and invalid input avoid host effects and unrequested stdin`() {
        NativePublicFixture(temporary).use { fixture ->
            // A stopped installation may still serve local metadata and reject local input.
            Files.writeString(fixture.installation.parent.resolve(INSTALLATION_SHUTDOWN_FENCE), "fenced\n")
            val commands = nativeMetadataCommands()
            commands.forEachIndexed { index, (arguments, exit) ->
                val label = "local-$index"
                val parent = fixture.start(label, arguments)
                // Intentionally leave stdin open and empty: local commands must not request it.
                fixture.assertExit(parent, exit, label)
                val text = Files.readString(temporary.resolve("$label.stdout"))
                if (arguments.contains("--help")) {
                    assertTrue(text.contains("kast ${arguments.first()}"), text)
                } else if (usageRejection(arguments)) {
                    assertEquals("", text, label)
                } else {
                    val document = oneDocument(text, schema = arguments.first() == "describe" && "input" in arguments)
                    when {
                        arguments.first() == "describe" ->
                            assertEquals("kast.cli.describe.v1", document.getValue("schema").jsonPrimitive.content)
                        arguments.contains("plan") ->
                            assertEquals("PLANNED", document.getValue("type").jsonPrimitive.content)
                        else -> assertEquals("REJECTED", document.getValue("type").jsonPrimitive.content)
                    }
                }
            }
            assertFalse(Files.exists(fixture.installation.resolve("state/run/one-shot")))
            assertFalse(Files.exists(fixture.home.resolve(".kast")))
        }
    }

    @Test
    fun `native file and explicit stdin plans preserve the same admitted document`() {
        NativePublicFixture(temporary).use { fixture ->
            val request =
                PublicToolContract.examples(PublicToolIdentity.QUERY_SYMBOLS)
                    .examples
                    .getValue("runByName")
                    .value
                    .toString()
            val file = fixture.home.resolve("request with spaces.json")
            Files.writeString(file, request)
            val fromFile = fixture.start("file", listOf("query", "plan", "--request", file.toString()))
            fixture.assertExit(fromFile, 0, "file")
            val fromStdin = fixture.start("stdin", listOf("query", "plan", "--request", "-"))
            fromStdin.outputStream.use { it.write(request.toByteArray()) }
            fixture.assertExit(fromStdin, 0, "stdin")
            val output = Files.readString(temporary.resolve("file.stdout"))
            val _ = oneDocument(output)
            assertEquals(output, Files.readString(temporary.resolve("stdin.stdout")))
            val invalid = fixture.start("invalid", listOf("query", "--request", "-"))
            invalid.outputStream.use { it.write("{} {}".toByteArray()) }
            fixture.assertExit(invalid, 2, "invalid")
            assertEquals(
                "REJECTED",
                oneDocument(Files.readString(temporary.resolve("invalid.stdout")))
                    .getValue("type")
                    .jsonPrimitive
                    .content,
            )
        }
    }

    @Test
    fun `signals close the admitted Unix query socket without replay`() {
        for ((signal, exit) in listOf("INT" to 130, "TERM" to 143)) {
            val evidence = Files.createDirectory(temporary.resolve(signal))
            NativePublicFixture(evidence).use { fixture ->
                NativePublicPeer(fixture, NativePeerReply.HOLD_QUERY).use { peer ->
                    fixture.startSemanticCoordinator()
                    assertFalse(Files.exists(fixture.installation.resolve("state/epoch.json")))
                    val parent = fixture.start("socket", semanticArguments(fixture))
                    peer.awaitQuery()
                    signalNativeProcess(parent, signal)
                    fixture.assertExit(parent, exit, "socket")
                    peer.assertConsumed()
                    assertEquals("", Files.readString(evidence.resolve("socket.stdout")))
                    assertInvocationRecordRemoved(fixture)
                }
            }
        }
    }

    @Test
    fun `native endpoint response admission rejects changed host duplicate keys and trailing data`() {
        for (reply in
            listOf(
                NativePeerReply.WRONG_HOST,
                NativePeerReply.WRONG_ROOT,
                NativePeerReply.INCOMPATIBLE,
                NativePeerReply.REPLACED_SOCKET,
                NativePeerReply.MALFORMED,
                NativePeerReply.DUPLICATE_KEY,
                NativePeerReply.TRAILING_DOCUMENT,
                NativePeerReply.HOST_REJECTION,
            )) {
            val evidence = Files.createDirectory(temporary.resolve(reply.name))
            NativePublicFixture(evidence).use { fixture ->
                NativePublicPeer(fixture, reply).use { peer ->
                    fixture.startSemanticCoordinator()
                    val parent = fixture.start("reply", semanticArguments(fixture))
                    fixture.assertExit(parent, if (reply == NativePeerReply.HOST_REJECTION) 2 else 6, "reply")
                    peer.assertConsumed()
                    assertEquals(
                        "REJECTED_DOCUMENT",
                        oneDocument(Files.readString(evidence.resolve("reply.stdout")))
                            .getValue("type")
                            .jsonPrimitive
                            .content,
                    )
                    assertInvocationRecordRemoved(fixture)
                }
            }
        }
    }

    @Test
    fun `the private entry serves a report that the public command rejects`() {
        val report = listOf("--internal-entrypoint=query", "report", "sites")
        NativePublicFixture(temporary).use { fixture ->
            fixture.assertExit(fixture.start("usage", report + "--json"), 2, "usage")
            assertEquals("REJECTED", replyType("usage"))
            fixture.assertExit(
                fixture.start("query", listOf("query", "sites", "--ref", ISSUED_REFERENCE, "--json")),
                2,
                "query",
            )
            assertEquals("REJECTED", replyType("query"))
            val public = fixture.start("public", listOf("report", "sites", "--ref", ISSUED_REFERENCE, "--json"))
            assertTrue(public.waitFor(20, TimeUnit.SECONDS))
            assertTrue(public.exitValue() != 0)
            assertEquals("", Files.readString(temporary.resolve("public.stdout")))

            // Without a coordinator, the JVM entry opens the same installed session for a report as for a query.
            val scope = listOf("--workspace", fixture.workspace.toString(), "--ref", ISSUED_REFERENCE, "--json")
            val fence = fixture.installation.parent.resolve(INSTALLATION_SHUTDOWN_FENCE)
            Files.writeString(fence, "fenced\n")
            val query = fixture.start("cold-query", listOf("query") + scope)
            assertTrue(query.waitFor(20, TimeUnit.SECONDS))
            fixture.assertExit(fixture.start("cold-report", report + scope), query.exitValue(), "cold-report")
            val stopped = Files.readString(temporary.resolve("cold-query.stdout"))
            assertTrue("OBSERVATION_UNAVAILABLE" in stopped, stopped)
            assertEquals(stopped, Files.readString(temporary.resolve("cold-report.stdout")))
        }
    }

    private fun replyType(label: String): String =
        oneDocument(Files.readString(temporary.resolve("$label.stdout"))).getValue("type").jsonPrimitive.content

    /** A usage rejection writes only stderr guidance; `--json` selects its rejected document with the same status. */
    private fun assertUsageRejectionDocument(
        fixture: NativePublicFixture,
        index: Int,
        arguments: List<String>,
        exit: Int,
    ) {
        assertEquals("", Files.readString(temporary.resolve("json-$index.stdout")))
        val label = "explicit-json-$index"
        fixture.assertExit(fixture.start(label, arguments + "--json"), exit, label)
        assertEquals(
            "REJECTED",
            oneDocument(Files.readString(temporary.resolve("$label.stdout"))).getValue("type").jsonPrimitive.content,
        )
    }

    private fun assertExplicitJson(fixture: NativePublicFixture, index: Int, arguments: List<String>, exit: Int) {
        val label = "explicit-json-$index"
        val explicit = fixture.start(label, arguments + "--json")
        fixture.assertExit(explicit, exit, label)
        assertEquals(
            Json.parseToJsonElement(Files.readString(temporary.resolve("json-$index.stdout"))),
            Json.parseToJsonElement(Files.readString(temporary.resolve("$label.stdout"))),
        )
    }

    private fun semanticArguments(fixture: NativePublicFixture): List<String> =
        listOf("query", "--workspace", fixture.workspace.toString(), "--name", "OrderService")

    /** The coordinator's operation lease holds a coordinator-served invocation, so no one-shot record remains. */
    private fun assertInvocationRecordRemoved(fixture: NativePublicFixture) {
        val records = fixture.installation.resolve("state/run/one-shot")
        if (Files.isDirectory(records)) Files.list(records).use { assertEquals(0L, it.count()) }
    }

    private fun oneDocument(text: String, schema: Boolean = false): JsonObject {
        assertTrue(text.endsWith("\n"))
        if (schema) assertTrue(text.startsWith("{\n  \"")) else assertEquals(1, text.count { it == '\n' })
        return Json.parseToJsonElement(text).jsonObject
    }
}

/** A reference in the issued form, which no Host in these tests issued. */
private const val ISSUED_REFERENCE = "exact:v5:AAAAAAAAAAAAAAAAAAAAAA"

private fun nativeMetadataCommands(): List<Pair<List<String>, Int>> =
    listOf(
        listOf("query", "--help") to 0,
        listOf("source", "--help") to 0,
        listOf("result", "--help") to 0,
        listOf("diagnostic", "--help") to 0,
        listOf("diagnostic", "check", "--help") to 0,
        listOf("describe") to 0,
        listOf("describe", "query", "--section", "input") to 0,
        listOf(
            "describe",
            "query",
            "--section",
            "input",
            "--pointer",
            "",
            "--max-returned-bytes",
            "1024",
        ) to 0,
        listOf("describe", "query", "--section", "examples") to 0,
        listOf("describe", "diagnostic.check", "--section", "input") to 0,
        listOf("describe", "diagnostic.check", "--section", "examples") to 0,
        listOf("query", "plan", "--name", "OrderService") to 0,
        listOf("query", "--name", "OrderService", "--max-returned-bytes", "4095") to 2,
        listOf("query", "--name", "OrderService", "--unknown") to 2,
        listOf("query", "--name", "OrderService", "--unknown", "--json") to 2,
        listOf("diagnostic", "check", "--path", ".", "--max-diagnostics", "0") to 2,
    )

/** An argument that the parser rejects, without a selector of machine output. */
private fun usageRejection(arguments: List<String>): Boolean = "--unknown" in arguments && "--json" !in arguments

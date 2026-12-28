package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.kernel.Refinement
import io.github.amichne.kast.protocol.contract.CallbackEffectDocument
import io.github.amichne.kast.protocol.contract.ChangeNextAction
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetDocument
import io.github.amichne.kast.protocol.contract.DeclaredEffectSetManifestDocument
import io.github.amichne.kast.protocol.contract.IdeLifecycleFailure
import io.github.amichne.kast.protocol.contract.QueryCompletionUnprovenReason
import io.github.amichne.kast.protocol.contract.ReadRecoveryAction
import io.github.amichne.kast.protocol.registry.PublicToolIdentity
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.serializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Every command and code the bundled guidance teaches must exist in the shipped CLI and protocol owners. */
class PublicSkillCommandDriftTest {
    private val guidance =
        listOf("SKILL.md", "recipes.md", "public-cli.md").associateWith {
            Files.readString(Path.of("../../../agent-tools/skills/kast/$it"))
        }

    // Illustrative values only; admission checks their shape, never their authority.
    private val placeholders =
        mapOf(
            "ref" to "exact:v5:AAAAAAAAAAAAAAAAAAAAAA",
            "exact_ref" to "exact:v5:AAAAAAAAAAAAAAAAAAAAAA",
            "result" to "result:v1:11111111-1111-1111-1111-111111111111",
            "next_cursor" to "1",
            "A" to "exact:v5:AAAAAAAAAAAAAAAAAAAAAA",
            "B" to "exact:v5:AAAAAAAAAAAAAAAAAAAAAQ",
            "callersA" to "result:v1:22222222-2222-2222-2222-222222222222",
            "tested" to "result:v1:33333333-3333-3333-3333-333333333333",
            "changed" to "result:v1:44444444-4444-4444-4444-444444444444",
        )

    @Test
    fun `the skill selects the set and invoker its example declares`() {
        val guide = guidance.getValue("public-cli.md")
        val section =
            guide.substringAfter("\n## Declared effect sets\n").substringBefore("\n## Compose retained results\n")
        val examples =
            Regex("```json\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(section).map { it.groupValues[1] }.toList()
        assertEquals(2, examples.size)
        val manifest = Json.decodeFromString<DeclaredEffectSetManifestDocument>(examples.first())
        val set = Json.decodeFromString<DeclaredEffectSetDocument>(examples.last())
        assertEquals("kast/effects/steps.json", manifest.files.values.single().value)
        val selection = "--declared-effects=${set.set.id.value}"
        assertTrue("kast find target --fields ref" in section)
        assertTrue("kast query --ref \"\$ref\" --relation callers $selection --json" in section)
        val example = "kast query --name target --relation callers $selection"
        assertTrue(example in publicCliHelp(PublicCliCommandId.DECLARED_EFFECTS_CHECK))
        val page = Files.readString(Path.of("../../../docs/public/callbacks.mdx"))
        val referenceSection = page.substringAfter("\n## Write a declared effect set\n").substringBefore("\n## ")
        val publicEffectSet = Regex("```json\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(referenceSection).last()
        assertEquals(set, Json.decodeFromString<DeclaredEffectSetDocument>(publicEffectSet.groupValues[1]))
        assertTrue(example in referenceSection)
        val rule = set.rules.values.single()
        assertEquals("steps.step", rule.id.value)
        assertEquals("demo.Steps", rule.callable.owner.value)
        assertEquals("step", rule.callable.name.value)
        assertEquals(0, rule.parameter.value)
        assertEquals("kotlin.Function0", rule.callable.parameters.values.single().value)
        val invoker = (rule.effect as CallbackEffectDocument.InvokedBy).member
        assertEquals("run", invoker.name.value)
        assertTrue(invoker.parameters.values.isEmpty())
    }

    @Test
    fun `every semantic command in the bundled guidance parses with the shipped CLI`() {
        val commands = guidance.values.flatMap(::semanticCommands)
        assertTrue(commands.size >= 12, "expected the guidance commands, found ${commands.size}")
        for (argv in commands) {
            val parsed = parsePublicCliArguments(argv)
            assertTrue(parsed is Refinement.Refined, "$argv -> $parsed")
            val command = (parsed as Refinement.Refined).value
            // Replay admits the query contract only; other operations are covered by the parser above.
            if (
                command is PublicCliCommand.Query &&
                    command.identity == PublicToolIdentity.QUERY_SYMBOLS &&
                    command.input is PublicCliInput.Lowered
            ) {
                val receipt = replayAdmission(argv)
                assertEquals(ReplayAdmissionType.ADMITTED, receipt.type, "$argv -> ${receipt.cause}")
            }
        }
    }

    /** A request document the skill tells an agent to write must pass the same admission as `kast query --request`. */
    @Test
    fun `every request document in the bundled guidance is admitted by the query contract`() {
        val requests =
            guidance.values
                .flatMap { text ->
                    Regex("```json\n(.*?)```", RegexOption.DOT_MATCHES_ALL).findAll(text).map { it.groupValues[1] }
                }
                .map { Json.parseToJsonElement(it.replace("REF_OF_A", placeholders.getValue("A"))) }
                .filter { it is JsonObject && "request" in it }
        assertTrue(requests.isNotEmpty(), "expected the guidance's request documents")
        for (request in requests) assertAdmittedAsRead(request.toString())
    }

    @Test
    fun `each request file of the public documentation is admitted as the command reads it`() {
        for (page in listOf("test-calls.mdx", "queries.mdx")) {
            val files =
                Regex("```json\n(.*?)```", RegexOption.DOT_MATCHES_ALL)
                    .findAll(Files.readString(Path.of("../../../docs/public/$page")))
                    .map { it.groupValues[1] }
                    .filter { "\"request\"" in it }
                    .toList()
            assertEquals(1, files.size, page)
            assertAdmittedAsRead(files.single())
        }
    }

    /** Binds each parameter that the document declares to a value of its type. */
    private fun assertAdmittedAsRead(document: String) {
        val values =
            mapOf("module" to "orders", "target" to "v1:function:shop.orders.refund:(shop/orders/Order)").filterKeys {
                "\"$it\"" in document
            }
        val argv = listOf("query", "plan", "--request", "-") + values.map { (name, value) -> "--bind=$name=$value" }
        val diagnostics = mutableListOf<String>()
        val output =
            preparePublicCli(
                argv = argv,
                input = document.byteInputStream(),
                directory = Path.of("."),
                diagnostic = diagnostics::add,
            )
        assertEquals(PublicShellExit.COMPLETE, output.exit, "$document -> ${output.text} $diagnostics")
    }

    @Test
    fun `documented exit statuses are published shell statuses`() {
        val published = PublicShellExit.entries.map { it.code }.toSet()
        val documented =
            guidance.values.flatMap { text ->
                Regex("""(?m)^\| (\d+) \|""").findAll(text).map { it.groupValues[1].toInt() } +
                    Regex("""Exit `(\d+)`""").findAll(text).map { it.groupValues[1].toInt() }
            }
        assertTrue(documented.toSet().containsAll(listOf(2, 4, 10, 124)), documented.toString())
        assertEquals(emptySet<Int>(), documented.toSet() - published)
    }

    @OptIn(ExperimentalSerializationApi::class)
    @Test
    fun `documented failure codes name current protocol values`() {
        val owned =
            IdeLifecycleFailure.entries.map { it.name } +
                QueryCompletionUnprovenReason.entries.map { it.name } +
                ChangeNextAction.entries.map { it.name } +
                serializer<ReadRecoveryAction>().descriptor.let { descriptor ->
                    (0 until descriptor.elementsCount).map(descriptor::getElementName)
                }
        val documented =
            guidance.values.flatMap { text ->
                Regex("""(?m)^\| `([A-Za-z_]+)` \|""").findAll(text).map { it.groupValues[1] }.toList()
            }
        assertTrue("GRADLE_DISTRIBUTION_UNAVAILABLE" in documented, documented.toString())
        assertEquals(emptySet<String>(), documented.toSet() - owned.toSet())
    }

    private fun semanticCommands(markdown: String): List<List<String>> =
        Regex("```sh\n(.*?)```", RegexOption.DOT_MATCHES_ALL)
            .findAll(markdown)
            .flatMap { block -> block.groupValues[1].replace("\\\n", " ").lines() }
            .map(String::trim)
            .mapNotNull(::kastArguments)
            .filter {
                it.firstOrNull() in setOf("query", "source", "result", "diagnostic", "declared-effects", "describe")
            }
            .toList()

    /**
     * The arguments that reach the shipped CLI. `kast recipe collect` forwards its flags to `kast query`; `kast recipe
     * call-sites --ref R` and `kast recipe uses --ref R` run a references query with the forwarded relation scope;
     * `kast recipe callers` runs the private `report callers`; `kast recipe check PATH` runs `kast diagnostic check`.
     * Other recipes, such as `kast find`, are not CLI parser commands.
     */
    private fun kastArguments(line: String): List<String>? = recipeArguments(asRecipe(line))

    /** `kast VERB ...` for an agent verb is `kast recipe VERB ...`, which the Go Control runs. */
    private fun asRecipe(line: String): String =
        AGENT_VERBS.firstOrNull { line.startsWith("kast $it ") }?.let { "$RECIPE ${line.removePrefix("kast ")}" }
            ?: line

    private fun recipeArguments(line: String): List<String>? =
        when {
            line.startsWith("$RECIPE collect ") -> listOf("query") + shellWords(line).drop(3)
            line.startsWith("$RECIPE callers ") -> listOf("report", "callers") + shellWords(line).drop(3)
            line.startsWith("$RECIPE callees ") -> relationQuery(shellWords(line).drop(3), "callees")
            line.startsWith("$RECIPE implementations ") -> {
                val forwarded = shellWords(line).drop(3)
                relationQuery(forwarded - "--supers", if ("--supers" in forwarded) "supers" else "implementations")
            }
            line.startsWith("$RECIPE check ") ->
                shellWords(line).drop(3).let { listOf("diagnostic", "check", "--path") + it }
            // With --dispatch, the recipe shell reads the supers, the overrides and their uses in several queries.
            line.startsWith("$RECIPE uses ") && "--dispatch" in shellWords(line) -> null
            line.startsWith("$RECIPE uses ") -> {
                val forwarded = shellWords(line).drop(3)
                listOf("query") +
                    forwarded.take(2) +
                    listOf("--relation", "references", "--output", "occurrences") +
                    forwarded.drop(2)
            }
            line.startsWith("kast ") -> shellWords(line).drop(1)
            else -> null
        }

    /** `kast recipe callees|implementations --ref R` runs one relation query of R with the forwarded scope. */
    private fun relationQuery(forwarded: List<String>, relation: String): List<String> =
        listOf("query") + forwarded.take(2) + listOf("--relation", relation) + forwarded.drop(2)

    /** Sufficient for the guidance's quoting: bare words, single quotes, and double quotes around one variable. */
    private fun shellWords(line: String): List<String> {
        val words = mutableListOf<String>()
        val word = StringBuilder()
        var started = false
        var index = 0
        while (index < line.length) {
            val char = line[index]
            when {
                char == ' ' -> {
                    if (started) words += word.toString()
                    word.clear()
                    started = false
                    index++
                }
                char == '\'' -> {
                    val end = line.indexOf('\'', index + 1).also { check(it > index) { "unclosed quote: $line" } }
                    word.append(line, index + 1, end)
                    started = true
                    index = end + 1
                }
                char == '"' -> {
                    val end = line.indexOf('"', index + 1).also { check(it > index) { "unclosed quote: $line" } }
                    word.append(expand(line.substring(index + 1, end), line))
                    started = true
                    index = end + 1
                }
                else -> {
                    word.append(char)
                    started = true
                    index++
                }
            }
        }
        if (started) words += word.toString()
        return words
    }

    private fun expand(quoted: String, line: String): String =
        Regex("""\$(\w+)""").replace(quoted) { match ->
            checkNotNull(placeholders[match.groupValues[1]]) { "unknown guidance variable in: $line" }
        }

    private companion object {
        const val RECIPE = "kast recipe"
        val AGENT_VERBS = listOf("callers", "callees", "implementations", "uses", "check")
    }
}

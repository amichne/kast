package io.github.amichne.kast.cli.publicshell

import io.github.amichne.kast.distribution.cli.SessionPreparationTrust
import io.github.amichne.kast.distribution.cli.SessionPreparationTrust.TRUSTED_WORKSPACE
import io.github.amichne.kast.distribution.cli.SessionPreparationTrust.TRUSTED_WORKTREE
import io.github.amichne.kast.distribution.cli.SessionPreparationTrust.UNTRUSTED
import io.github.amichne.kast.distribution.managed.CanonicalRoot
import io.github.amichne.kast.distribution.managed.CanonicalRootDiscovery
import io.github.amichne.kast.distribution.managed.FilesystemCanonicalRootDiscovery
import java.io.ByteArrayInputStream
import java.nio.file.Files
import java.nio.file.Path
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir

class HookEagerPreparationTest {
    @TempDir lateinit var temporary: Path

    @Test
    fun `a trusted root launches its own explicit wait and an untrusted root launches nothing`() {
        val installation = temporary.resolve("installation")
        val root = gradleRoot()
        val launched = mutableListOf<List<String>>()
        val expected =
            listOf(
                installation.resolve("share/kast/libexec/kast-management").toString(),
                "--internal-entrypoint=query",
                "workspace",
                "wait",
                "--workspace",
                root.path.toString(),
            )
        for ((trust, result) in
            listOf(
                SessionPreparationTrust.TRUSTED_WORKSPACE to HookEagerPreparation.STARTED_WORKSPACE,
                SessionPreparationTrust.TRUSTED_WORKTREE to HookEagerPreparation.STARTED_WORKTREE,
            )) {
            val seen = eagerPreparation(installation, root, { _, _ -> trust }) { launched.add(it) }
            assertEquals(result, seen)
        }
        assertEquals(listOf(expected, expected), launched)
        launched.clear()
        val passive =
            eagerPreparation(installation, root, { _, _ -> SessionPreparationTrust.UNTRUSTED }) { launched.add(it) }
        assertEquals(HookEagerPreparation.PASSIVE, passive)
        assertEquals(emptyList<List<String>>(), launched)
        val trusted = { _: Path, _: Path -> SessionPreparationTrust.TRUSTED_WORKSPACE }
        assertEquals(HookEagerPreparation.LAUNCH_FAILED, eagerPreparation(installation, root, trusted) { false })
    }

    @Test
    fun `the session context says what the hook did for each outcome`() {
        val root = gradleRoot()
        val contexts =
            HookEagerPreparation.entries.associateWith { outcome ->
                val output =
                    preparePublicHook(
                        listOf("hook", "session-start", "--host", "plain", "--workspace", root.path.toString()),
                        ByteArrayInputStream(ByteArray(0)),
                        session =
                            SessionPreparation({ error("One project needs no choice") }) { selected ->
                                assertEquals(root, selected)
                                outcome
                            },
                    ) { _, _ ->
                        error("A session hook never waits on preparation")
                    }
                assertEquals(PublicShellExit.COMPLETE, output.exit)
                Json.parseToJsonElement(output.text).jsonObject.getValue("additionalContext").jsonPrimitive.content
            }
        assertTrue(contexts.getValue(HookEagerPreparation.STARTED_WORKSPACE).contains("in the background"))
        assertTrue(contexts.getValue(HookEagerPreparation.STARTED_WORKTREE).contains("checkout"))
        assertTrue(contexts.getValue(HookEagerPreparation.PASSIVE).contains("first semantic query"))
        assertTrue(contexts.getValue(HookEagerPreparation.LAUNCH_FAILED).contains("could not start"))
        assertEquals(HookEagerPreparation.entries.size, contexts.values.toSet().size)
        for ((outcome, context) in contexts) {
            assertTrue(context.endsWith("\n\n$SESSION_ROUTING"), "$outcome keeps the routing paragraph")
        }
        assertTrue(SESSION_ROUTING.contains("Run `kast find NAME...` instead of grep or rg"))
        assertTrue(SESSION_ROUTING.contains("inside a bug fix"))
        // Re-sent on every model turn: a longer paragraph costs every turn of every session.
        assertTrue(SESSION_ROUTING.length <= 420, "routing paragraph is ${SESSION_ROUTING.length} characters")
    }

    @Test
    fun `a session above one project prepares it and names where to run Kast`() {
        val root = gradleRoot()
        Files.createDirectories(temporary.resolve("documents/.git"))
        val context = contextAbove { selected ->
            assertEquals(root, selected)
            HookEagerPreparation.STARTED_WORKSPACE
        }
        assertTrue(context.startsWith("Run Kast commands from the Gradle project ${root.path}. Kast is preparing"))
        assertTrue(context.endsWith("\n\n$SESSION_ROUTING"))
    }

    @Test
    fun `a session above several projects names a bounded list and starts no Host`() {
        for (index in 1..7) {
            val project = Files.createDirectories(temporary.resolve("project$index"))
            Files.writeString(project.resolve("settings.gradle.kts"), "")
        }
        val context = contextAbove { error("Several projects must not start Hosts") }
        val start = temporary.toRealPath()
        assertTrue(context.contains("$start/project1, $start/project2"))
        assertTrue(context.contains("$start/project5 and 2 more"))
        assertTrue(!context.contains("project6"))
        assertTrue(context.endsWith("\n\n$SESSION_ROUTING"))
    }

    @Test
    fun `a session above several projects prepares the only one that an earlier query used`() {
        val (used, other) = severalProjects()
        val context =
            contextAbove({ if (it == used) TRUSTED_WORKSPACE else UNTRUSTED }) { selected ->
                assertEquals(used, selected)
                HookEagerPreparation.STARTED_WORKSPACE
            }
        assertTrue(
            context.startsWith("Run each Kast command from inside its Gradle project: ${used.path}, ${other.path}")
        )
        assertTrue(context.contains("Earlier queries used only ${used.path}. Kast is preparing"))
        assertTrue(context.endsWith("\n\n$SESSION_ROUTING"))
    }

    @Test
    fun `several used projects and a worktree without its checkout start no Host`() {
        val (first, second) = severalProjects()
        for (trust in listOf(TRUSTED_WORKSPACE, TRUSTED_WORKTREE)) {
            val context = contextAbove({ trust }) { error("$trust must not start Hosts") }
            assertTrue(context.contains("${first.path}, ${second.path}. Kast defers"))
        }
    }

    private fun severalProjects(): Pair<CanonicalRoot, CanonicalRoot> = gradleRoot("first") to gradleRoot("second")

    private fun contextAbove(
        trust: (CanonicalRoot) -> SessionPreparationTrust = { UNTRUSTED },
        eager: (CanonicalRoot) -> HookEagerPreparation,
    ): String {
        val output =
            preparePublicHook(
                listOf("hook", "session-start", "--host", "plain", "--workspace", temporary.toString()),
                ByteArrayInputStream(ByteArray(0)),
                session = SessionPreparation(trust, eager),
            ) { _, _ ->
                error("A session hook never waits on preparation")
            }
        assertEquals(PublicShellExit.COMPLETE, output.exit)
        return Json.parseToJsonElement(output.text).jsonObject.getValue("additionalContext").jsonPrimitive.content
    }

    @Test
    fun `a directory outside any Gradle build never reaches the trust check`() {
        val output =
            preparePublicHook(
                listOf("hook", "session-start", "--host", "agent", "--workspace", temporary.toString()),
                ByteArrayInputStream(ByteArray(0)),
                session = SessionPreparation({ error("Non-project trust check") }) { error("Non-project preparation") },
            ) { _, _ ->
                error("Non-project preparation")
            }
        assertEquals(PublicShellExit.COMPLETE, output.exit)
        assertEquals(emptySet<String>(), Json.parseToJsonElement(output.text).jsonObject.keys)
    }

    private fun gradleRoot(name: String = "project") =
        Files.createDirectories(temporary.resolve(name)).let { project ->
            Files.writeString(project.resolve("settings.gradle.kts"), "")
            (FilesystemCanonicalRootDiscovery.discover(project) as CanonicalRootDiscovery.Discovered).root
        }
}
